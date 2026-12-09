package io.github.ekansh116.uec.profile

import android.content.Context
import io.github.ekansh116.uec.mapping.ActiveMappingSnapshot
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.MappingRepository
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Immutable UI/observer snapshot of all profiles, isolated observed capabilities,
 * active profile selection, and connected Bluetooth device resolution.
 */
data class DeviceProfileRepositoryState(
    val profiles: List<DeviceProfile> = emptyList(),
    val capabilitiesByProfileId: Map<String, DeviceCapabilities> = emptyMap(),
    val activeProfile: DeviceProfile,
    val activeCapabilities: DeviceCapabilities = DeviceCapabilities.empty(),
    val selectionReason: ProfileSelectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
    val connectedDevices: List<DeviceIdentity> = emptyList(),
    val unmatchedConnectedDevice: DeviceIdentity? = null,
) {
    fun capabilitiesFor(profileId: String): DeviceCapabilities =
        capabilitiesByProfileId[profileId] ?: DeviceCapabilities.empty()
}

/**
 * Thread-safe, persistent repository coordinating per-device profiles, isolated observed
 * capabilities, device matching / unknown-device fallback, and lock-free active mapping reads
 * for [io.github.ekansh116.uec.mapping.GestureMappingEngine].
 */
class DeviceProfileRepository(
    private val storage: DeviceProfileStorage = InMemoryDeviceProfileStorage(),
    private val mappingRepository: MappingRepository? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Any()

    private var storeSnapshot: DeviceProfileStoreSnapshot
    private var connectedDevices: List<DeviceIdentity> = emptyList()
    private var lastConnectionSignature: String? = null
    private var sessionTiedToConnectedDevice: Boolean = false

    private val _state: MutableStateFlow<DeviceProfileRepositoryState>
    val state: StateFlow<DeviceProfileRepositoryState>

    @Volatile
    private var activeMappingSnapshot: ActiveMappingSnapshot

    init {
        val loaded = normalizeSnapshot(storage.load(clockMs()), clockMs())
        storeSnapshot = loaded
        val active = resolveActiveProfileLocked(loaded)
        activeMappingSnapshot = ActiveMappingSnapshot(
            profileId = active.id,
            profileName = active.displayName,
            configuration = active.mappingConfig,
        )
        mappingRepository?.replaceActiveSnapshot(active.mappingConfig)
        _state = MutableStateFlow(buildUiStateLocked())
        state = _state.asStateFlow()
    }

    /**
     * Lock-free volatile read for the latency-critical media-button hot path.
     */
    fun currentActiveMappingSnapshot(): ActiveMappingSnapshot = activeMappingSnapshot

    fun currentState(): DeviceProfileRepositoryState = _state.value

    fun createProfile(
        displayName: String,
        deviceIdentity: DeviceIdentityReference? = null,
        initialMappings: MappingConfiguration? = null,
        copyMappingsFromProfileId: String? = null,
        notes: String = "",
        autoActivateOnConnect: Boolean = true,
        activateImmediately: Boolean = false,
    ): DeviceProfile {
        return synchronized(lock) {
            val now = clockMs()
            val cleanedIdentity = sanitizeIdentityReference(deviceIdentity)
            val resolvedName = displayName.trim().ifBlank {
                cleanedIdentity?.lastKnownDeviceName ?: "Unnamed Profile"
            }
            val copiedConfig = copyMappingsFromProfileId?.let { srcId ->
                storeSnapshot.profiles.firstOrNull { it.id == srcId }?.mappingConfig
            }
            val finalMappings = initialMappings ?: copiedConfig ?: MappingConfiguration()
            val origin = if (cleanedIdentity != null) {
                ProfileOrigin.DEVICE_BOUND
            } else {
                ProfileOrigin.USER_CREATED
            }
            val newId = generateUniqueProfileIdLocked()
            val created = DeviceProfile(
                id = newId,
                displayName = resolvedName,
                deviceIdentity = cleanedIdentity,
                mappingConfig = finalMappings.copy(mappings = finalMappings.mappings.toMap()),
                metadata = ProfileMetadata(
                    schemaVersion = ProfileMetadata.CURRENT_SCHEMA_VERSION,
                    notes = notes.trim(),
                    autoActivateOnConnect = autoActivateOnConnect,
                    origin = origin,
                ),
                createdAtMs = now,
                updatedAtMs = now,
                isDefaultFallback = false,
            )

            val nextProfiles = storeSnapshot.profiles + created
            val nextCaps = storeSnapshot.capabilitiesByProfileId.toMutableMap().apply {
                // Observed capabilities always start unverified for a newly created profile.
                put(newId, DeviceCapabilities.empty())
            }

            val nextActiveId = if (activateImmediately) newId else storeSnapshot.activeProfileId
            val nextReason = if (activateImmediately) {
                val primary = connectedDevices.firstOrNull()
                val matchesPrimary = primary != null &&
                    DeviceProfileMatcher.findBestMatch(listOf(created), primary).profile?.id == created.id
                if (matchesPrimary) {
                    sessionTiedToConnectedDevice = true
                    ProfileSelectionReason.AUTO_MATCHED_DEVICE
                } else {
                    sessionTiedToConnectedDevice = connectedDevices.isNotEmpty()
                    ProfileSelectionReason.USER_SELECTED
                }
            } else {
                storeSnapshot.selectionReason
            }

            commitSnapshotLocked(
                storeSnapshot.copy(
                    profiles = nextProfiles,
                    capabilitiesByProfileId = nextCaps,
                    activeProfileId = nextActiveId,
                    selectionReason = nextReason,
                )
            )
            created
        }
    }

    fun updateProfile(
        profileId: String,
        displayName: String? = null,
        notes: String? = null,
        autoActivateOnConnect: Boolean? = null,
        deviceIdentity: DeviceIdentityReference? = UNCHANGED_IDENTITY,
    ): DeviceProfile? {
        return synchronized(lock) {
            val existing = storeSnapshot.profiles.firstOrNull { it.id == profileId } ?: return null
            val now = clockMs()
            val updatedIdentity = if (existing.isDefaultFallback) {
                null
            } else if (deviceIdentity === UNCHANGED_IDENTITY) {
                existing.deviceIdentity
            } else {
                sanitizeIdentityReference(deviceIdentity)
            }
            val updatedName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.displayName
            val updated = existing.copy(
                displayName = updatedName,
                deviceIdentity = updatedIdentity,
                metadata = existing.metadata.copy(
                    notes = notes?.trim() ?: existing.metadata.notes,
                    autoActivateOnConnect = if (existing.isDefaultFallback) {
                        false
                    } else {
                        autoActivateOnConnect ?: existing.metadata.autoActivateOnConnect
                    },
                ),
                updatedAtMs = now,
            )

            val nextProfiles = storeSnapshot.profiles.map { if (it.id == profileId) updated else it }
            commitSnapshotLocked(storeSnapshot.copy(profiles = nextProfiles))
            updated
        }
    }

    fun duplicateProfile(
        sourceProfileId: String,
        newDisplayName: String? = null,
        preserveDeviceBinding: Boolean = false,
        activateImmediately: Boolean = false,
    ): DeviceProfile? {
        return synchronized(lock) {
            val source = storeSnapshot.profiles.firstOrNull { it.id == sourceProfileId } ?: return null
            val now = clockMs()
            val resolvedName = newDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${source.displayName} (Copy)"
            val newId = generateUniqueProfileIdLocked()
            val duplicated = DeviceProfile(
                id = newId,
                displayName = resolvedName,
                deviceIdentity = if (preserveDeviceBinding && !source.isDefaultFallback) {
                    source.deviceIdentity
                } else {
                    null
                },
                mappingConfig = source.mappingConfig.copy(mappings = source.mappingConfig.mappings.toMap()),
                metadata = source.metadata.copy(
                    autoActivateOnConnect = if (preserveDeviceBinding && !source.isDefaultFallback) {
                        source.metadata.autoActivateOnConnect
                    } else {
                        true
                    },
                    origin = ProfileOrigin.DUPLICATED,
                ),
                createdAtMs = now,
                updatedAtMs = now,
                isDefaultFallback = false,
            )

            val nextProfiles = storeSnapshot.profiles + duplicated
            val nextCaps = storeSnapshot.capabilitiesByProfileId.toMutableMap().apply {
                put(newId, DeviceCapabilities.empty())
            }
            val nextActiveId = if (activateImmediately) newId else storeSnapshot.activeProfileId
            val nextReason = if (activateImmediately) {
                sessionTiedToConnectedDevice = connectedDevices.isNotEmpty()
                ProfileSelectionReason.USER_SELECTED
            } else {
                storeSnapshot.selectionReason
            }

            commitSnapshotLocked(
                storeSnapshot.copy(
                    profiles = nextProfiles,
                    capabilitiesByProfileId = nextCaps,
                    activeProfileId = nextActiveId,
                    selectionReason = nextReason,
                )
            )
            duplicated
        }
    }

    fun deleteProfile(profileId: String): Boolean {
        return synchronized(lock) {
            val target = storeSnapshot.profiles.firstOrNull { it.id == profileId } ?: return false
            if (target.isDefaultFallback || target.id == DeviceProfile.DEFAULT_PROFILE_ID) {
                return false
            }

            val remainingProfiles = storeSnapshot.profiles.filterNot { it.id == profileId }
            val remainingCaps = storeSnapshot.capabilitiesByProfileId.toMutableMap().apply {
                remove(profileId)
            }
            val deletingActive = storeSnapshot.activeProfileId == profileId
            val nextActiveId = if (deletingActive) {
                DeviceProfile.DEFAULT_PROFILE_ID
            } else {
                storeSnapshot.activeProfileId
            }
            val nextReason = if (deletingActive) {
                if (connectedDevices.isNotEmpty()) {
                    ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK
                } else {
                    ProfileSelectionReason.DEFAULT_FALLBACK
                }
            } else {
                storeSnapshot.selectionReason
            }

            commitSnapshotLocked(
                storeSnapshot.copy(
                    profiles = remainingProfiles,
                    capabilitiesByProfileId = remainingCaps,
                    activeProfileId = nextActiveId,
                    selectionReason = nextReason,
                )
            )
            true
        }
    }

    fun selectProfile(profileId: String): Boolean {
        return synchronized(lock) {
            val exists = storeSnapshot.profiles.any { it.id == profileId }
            if (!exists) return false

            sessionTiedToConnectedDevice = connectedDevices.isNotEmpty()
            val reason = if (profileId == DeviceProfile.DEFAULT_PROFILE_ID &&
                connectedDevices.isEmpty()
            ) {
                ProfileSelectionReason.DEFAULT_FALLBACK
            } else {
                ProfileSelectionReason.USER_SELECTED
            }

            commitSnapshotLocked(
                storeSnapshot.copy(
                    activeProfileId = profileId,
                    selectionReason = reason,
                )
            )
            true
        }
    }

    fun setProfileMappingEnabled(profileId: String, enabled: Boolean): Boolean {
        return updateProfileMappingsLocked(profileId) { current ->
            current.copy(isEnabled = enabled)
        }
    }

    fun setProfileMapping(
        profileId: String,
        trigger: NormalizedTrigger,
        action: MappedActionType,
    ): Boolean {
        return updateProfileMappingsLocked(profileId) { current ->
            val updatedMap = current.mappings.toMutableMap().apply {
                put(trigger, action)
            }
            current.copy(mappings = updatedMap)
        }
    }

    fun resetProfileMappings(profileId: String): Boolean {
        return updateProfileMappingsLocked(profileId) {
            MappingConfiguration()
        }
    }

    fun setActiveMappingEnabled(enabled: Boolean) {
        synchronized(lock) {
            setProfileMappingEnabled(storeSnapshot.activeProfileId, enabled)
        }
    }

    fun setActiveMapping(trigger: NormalizedTrigger, action: MappedActionType) {
        synchronized(lock) {
            setProfileMapping(storeSnapshot.activeProfileId, trigger, action)
        }
    }

    fun resetActiveMappings() {
        synchronized(lock) {
            resetProfileMappings(storeSnapshot.activeProfileId)
        }
    }

    /**
     * Records an observed hardware input event as [ObservedSupportState.DETECTED] for the target
     * (or currently active) profile without modifying user-defined mappings or device identity.
     * Should be invoked off the latency-critical dispatch path.
     */
    fun recordObservedInput(
        trigger: NormalizedTrigger,
        rawKeyCode: Int? = null,
        profileId: String? = null,
    ) {
        synchronized(lock) {
            val targetId = profileId?.takeIf { id -> storeSnapshot.profiles.any { it.id == id } }
                ?: storeSnapshot.activeProfileId
            val existingCaps = storeSnapshot.capabilitiesByProfileId[targetId] ?: DeviceCapabilities.empty()
            val updatedCaps = existingCaps.withObservedInput(
                trigger = trigger,
                rawKeyCode = rawKeyCode,
                observedAtMs = clockMs(),
            )
            if (updatedCaps == existingCaps) return

            val nextCapsMap = storeSnapshot.capabilitiesByProfileId.toMutableMap().apply {
                put(targetId, updatedCaps)
            }
            commitSnapshotLocked(
                storeSnapshot.copy(capabilitiesByProfileId = nextCapsMap)
            )
        }
    }

    fun resetProfileCapabilities(profileId: String): Boolean {
        return synchronized(lock) {
            if (storeSnapshot.profiles.none { it.id == profileId }) return false
            val nextCapsMap = storeSnapshot.capabilitiesByProfileId.toMutableMap().apply {
                put(profileId, DeviceCapabilities.empty())
            }
            commitSnapshotLocked(storeSnapshot.copy(capabilitiesByProfileId = nextCapsMap))
            true
        }
    }

    /**
     * Reconciles the active profile when connected Bluetooth audio devices change.
     *
     * Avoids overriding a user's offline manual selection at startup when no Bluetooth device is
     * connected, and falls back to the Default Profile whenever an unknown device connects or a
     * device-scoped connection disconnects.
     */
    fun onConnectedDevicesChanged(rawConnectedDevices: List<DeviceIdentity>) {
        synchronized(lock) {
            val deduped = DeviceIdentityResolver.deduplicateConnectedDevices(rawConnectedDevices)
            val newSignature = connectionSignatureFor(deduped)
            val prevSignature = lastConnectionSignature
            val devicesChanged = prevSignature != newSignature

            connectedDevices = deduped
            lastConnectionSignature = newSignature

            if (!devicesChanged) {
                // Keep UI connected-device metadata fresh without clobbering manual overrides.
                _state.value = buildUiStateLocked()
                return
            }

            if (deduped.isNotEmpty()) {
                val primary = deduped.first()
                val match = DeviceProfileMatcher.findBestMatch(storeSnapshot.profiles, primary)
                val matchedProfile = match.profile
                if (matchedProfile != null && matchedProfile.metadata.autoActivateOnConnect) {
                    sessionTiedToConnectedDevice = true
                    commitSnapshotLocked(
                        storeSnapshot.copy(
                            activeProfileId = matchedProfile.id,
                            selectionReason = ProfileSelectionReason.AUTO_MATCHED_DEVICE,
                        )
                    )
                } else {
                    sessionTiedToConnectedDevice = true
                    commitSnapshotLocked(
                        storeSnapshot.copy(
                            activeProfileId = DeviceProfile.DEFAULT_PROFILE_ID,
                            selectionReason = ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK,
                        )
                    )
                }
            } else {
                // Only revert to Default Fallback if the prior state was tied to an active device
                // connection session (do not clobber a persisted offline manual selection on startup).
                val hadConnectedBefore = !prevSignature.isNullOrEmpty()
                val shouldRevertToDefault = hadConnectedBefore && (
                    sessionTiedToConnectedDevice ||
                        storeSnapshot.selectionReason == ProfileSelectionReason.AUTO_MATCHED_DEVICE ||
                        storeSnapshot.selectionReason == ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK
                    )
                sessionTiedToConnectedDevice = false
                if (shouldRevertToDefault) {
                    commitSnapshotLocked(
                        storeSnapshot.copy(
                            activeProfileId = DeviceProfile.DEFAULT_PROFILE_ID,
                            selectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
                        )
                    )
                } else {
                    _state.value = buildUiStateLocked()
                }
            }
        }
    }

    private fun updateProfileMappingsLocked(
        profileId: String,
        transform: (MappingConfiguration) -> MappingConfiguration,
    ): Boolean {
        val existing = storeSnapshot.profiles.firstOrNull { it.id == profileId } ?: return false
        val updatedConfig = transform(existing.mappingConfig)
        if (updatedConfig == existing.mappingConfig) return true

        val updatedProfile = existing.copy(
            mappingConfig = updatedConfig,
            updatedAtMs = clockMs(),
        )
        val nextProfiles = storeSnapshot.profiles.map { if (it.id == profileId) updatedProfile else it }
        commitSnapshotLocked(storeSnapshot.copy(profiles = nextProfiles))
        return true
    }

    private fun commitSnapshotLocked(nextSnapshot: DeviceProfileStoreSnapshot) {
        val normalized = normalizeSnapshot(nextSnapshot, clockMs())
        storage.save(normalized)
        storeSnapshot = normalized
        val active = resolveActiveProfileLocked(normalized)
        activeMappingSnapshot = ActiveMappingSnapshot(
            profileId = active.id,
            profileName = active.displayName,
            configuration = active.mappingConfig,
        )
        mappingRepository?.replaceActiveSnapshot(active.mappingConfig)
        _state.value = buildUiStateLocked()
    }

    private fun resolveActiveProfileLocked(snapshot: DeviceProfileStoreSnapshot): DeviceProfile =
        snapshot.profiles.firstOrNull { it.id == snapshot.activeProfileId }
            ?: snapshot.profiles.firstOrNull { it.isDefaultFallback }
            ?: snapshot.profiles.first()

    private fun buildUiStateLocked(): DeviceProfileRepositoryState {
        val active = resolveActiveProfileLocked(storeSnapshot)
        val activeCaps = storeSnapshot.capabilitiesByProfileId[active.id] ?: DeviceCapabilities.empty()
        val primaryConnected = connectedDevices.firstOrNull()
        val unmatched = if (primaryConnected != null &&
            DeviceProfileMatcher.findBestMatch(storeSnapshot.profiles, primaryConnected).profile == null
        ) {
            primaryConnected
        } else {
            null
        }
        return DeviceProfileRepositoryState(
            profiles = storeSnapshot.profiles,
            capabilitiesByProfileId = storeSnapshot.capabilitiesByProfileId,
            activeProfile = active,
            activeCapabilities = activeCaps,
            selectionReason = storeSnapshot.selectionReason,
            connectedDevices = connectedDevices,
            unmatchedConnectedDevice = unmatched,
        )
    }

    private fun sanitizeIdentityReference(ref: DeviceIdentityReference?): DeviceIdentityReference? {
        if (ref == null) return null
        val stable = ref.stableKey?.trim()?.takeIf { it.isNotEmpty() }
        val name = DeviceIdentityResolver.sanitizeDisplayName(ref.lastKnownDeviceName)
        if (stable == null && name == null) return null
        val source = when {
            stable != null -> IdentifierSource.HARDWARE_ADDRESS_HASH
            name != null -> IdentifierSource.NAME_FALLBACK
            else -> IdentifierSource.UNAVAILABLE
        }
        return ref.copy(
            stableKey = stable,
            lastKnownDeviceName = name,
            identifierSource = source,
        )
    }

    private fun generateUniqueProfileIdLocked(): String {
        val existingIds = storeSnapshot.profiles.mapTo(HashSet()) { it.id }
        var candidate = idGenerator().trim()
        while (candidate.isEmpty() || candidate == DeviceProfile.DEFAULT_PROFILE_ID || candidate in existingIds) {
            candidate = UUID.randomUUID().toString()
        }
        return candidate
    }

    private fun connectionSignatureFor(devices: List<DeviceIdentity>): String {
        if (devices.isEmpty()) return ""
        return devices.joinToString("|") { device ->
            when {
                device.hasStableKey -> "k:${device.stableKey}"
                device.normalizedName != null -> "n:${device.normalizedName}"
                else -> "u:${device.transportType.name}:${device.ephemeralRouteId ?: -1}"
            }
        }
    }

    companion object {
        private val UNCHANGED_IDENTITY = DeviceIdentityReference(
            stableKey = "__UNCHANGED__",
            lastKnownDeviceName = "__UNCHANGED__",
        )

        @Volatile
        private var instance: DeviceProfileRepository? = null

        fun getInstance(context: Context): DeviceProfileRepository {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    DeviceProfileRepository(
                        storage = PersistedDeviceProfileStorage(appContext),
                        mappingRepository = MappingRepository.getInstance(appContext),
                    ).also { instance = it }
                }
            }
        }
    }
}
