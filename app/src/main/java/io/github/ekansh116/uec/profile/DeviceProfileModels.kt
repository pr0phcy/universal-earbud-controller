package io.github.ekansh116.uec.profile

import io.github.ekansh116.uec.mapping.MappingConfiguration

/**
 * Provenance of a [DeviceProfile].
 */
enum class ProfileOrigin(val label: String) {
    BUILTIN_DEFAULT("Built-in Default"),
    MIGRATED_LEGACY("Migrated Config"),
    USER_CREATED("User Created"),
    DUPLICATED("Duplicated"),
    DEVICE_BOUND("Device Bound"),
}

/**
 * Non-mapping metadata attached to a [DeviceProfile].
 */
data class ProfileMetadata(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val notes: String = "",
    val autoActivateOnConnect: Boolean = true,
    val origin: ProfileOrigin = ProfileOrigin.USER_CREATED,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Persistent device profile pairing user-defined [mappingConfig] with an optional
 * [deviceIdentity] reference and [metadata]. Observed capabilities are kept separately in
 * [DeviceCapabilities].
 */
data class DeviceProfile(
    val id: String,
    val displayName: String,
    val deviceIdentity: DeviceIdentityReference? = null,
    val mappingConfig: MappingConfiguration = MappingConfiguration(),
    val metadata: ProfileMetadata = ProfileMetadata(),
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val isDefaultFallback: Boolean = false,
) {
    val isBoundToDevice: Boolean
        get() = deviceIdentity != null &&
            (deviceIdentity.hasStableKey || deviceIdentity.normalizedLastKnownName != null)

    companion object {
        const val DEFAULT_PROFILE_ID = "default-fallback"
        const val DEFAULT_PROFILE_NAME = "Default Profile"

        fun createDefaultFallback(
            mappingConfig: MappingConfiguration = MappingConfiguration(),
            createdAtMs: Long,
            updatedAtMs: Long = createdAtMs,
            origin: ProfileOrigin = ProfileOrigin.BUILTIN_DEFAULT,
        ): DeviceProfile = DeviceProfile(
            id = DEFAULT_PROFILE_ID,
            displayName = DEFAULT_PROFILE_NAME,
            deviceIdentity = null,
            mappingConfig = mappingConfig,
            metadata = ProfileMetadata(
                schemaVersion = ProfileMetadata.CURRENT_SCHEMA_VERSION,
                notes = "Fallback profile used when no device-specific profile matches.",
                autoActivateOnConnect = false,
                origin = origin,
            ),
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            isDefaultFallback = true,
        )
    }
}

/**
 * Explains why the currently active profile is selected.
 */
enum class ProfileSelectionReason(val label: String) {
    DEFAULT_FALLBACK("Default fallback"),
    UNKNOWN_DEVICE_FALLBACK("Unknown-device fallback"),
    AUTO_MATCHED_DEVICE("Matched connected device"),
    USER_SELECTED("Selected by user"),
}

enum class MatchKind {
    STABLE_HARDWARE_ID,
    NAME_FALLBACK,
    NONE,
}

data class DeviceMatchResult(
    val profile: DeviceProfile?,
    val matchKind: MatchKind,
    val isAmbiguous: Boolean = false,
)

/**
 * Deterministic matcher correlating a connected [DeviceIdentity] to saved [DeviceProfile]s.
 *
 * Isolation guarantee: if both the connected device and a profile carry stable hardware keys
 * that differ, they never match by display name alone.
 */
object DeviceProfileMatcher {

    fun findBestMatch(
        profiles: List<DeviceProfile>,
        connectedDevice: DeviceIdentity?,
    ): DeviceMatchResult {
        if (connectedDevice == null || !connectedDevice.isIdentifiable) {
            return DeviceMatchResult(profile = null, matchKind = MatchKind.NONE)
        }

        val candidates = profiles.filter { !it.isDefaultFallback && it.deviceIdentity != null }
        if (candidates.isEmpty()) {
            return DeviceMatchResult(profile = null, matchKind = MatchKind.NONE)
        }

        if (connectedDevice.hasStableKey) {
            val exactHardwareMatches = candidates.filter {
                it.deviceIdentity?.stableKey == connectedDevice.stableKey
            }
            if (exactHardwareMatches.isNotEmpty()) {
                val best = exactHardwareMatches.maxByOrNull { it.updatedAtMs }!!
                return DeviceMatchResult(profile = best, matchKind = MatchKind.STABLE_HARDWARE_ID)
            }

            // Never fall back to name-matching against profiles bound to a different stable key.
            val connectedName = connectedDevice.normalizedName
            if (connectedName != null) {
                val unboundNameMatches = candidates.filter {
                    it.deviceIdentity?.stableKey == null &&
                        it.deviceIdentity?.normalizedLastKnownName == connectedName
                }
                if (unboundNameMatches.size == 1) {
                    return DeviceMatchResult(
                        profile = unboundNameMatches.single(),
                        matchKind = MatchKind.NAME_FALLBACK,
                    )
                }
                if (unboundNameMatches.size > 1) {
                    return DeviceMatchResult(profile = null, matchKind = MatchKind.NONE, isAmbiguous = true)
                }
            }

            return DeviceMatchResult(profile = null, matchKind = MatchKind.NONE)
        }

        // Runtime hardware identity unavailable (e.g., BLUETOOTH_CONNECT denied or API < 28):
        // match by normalized name only if exactly one profile unambiguously owns that name.
        val connectedName = connectedDevice.normalizedName ?: return DeviceMatchResult(null, MatchKind.NONE)
        val nameMatches = candidates.filter {
            it.deviceIdentity?.normalizedLastKnownName == connectedName
        }
        return when (nameMatches.size) {
            1 -> DeviceMatchResult(profile = nameMatches.single(), matchKind = MatchKind.NAME_FALLBACK)
            0 -> DeviceMatchResult(profile = null, matchKind = MatchKind.NONE)
            else -> DeviceMatchResult(profile = null, matchKind = MatchKind.NONE, isAmbiguous = true)
        }
    }
}

/**
 * Complete persisted state snapshot keeping profiles, device identities, and observed
 * capabilities clearly organized and versioned.
 */
data class DeviceProfileStoreSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val profiles: List<DeviceProfile>,
    val capabilitiesByProfileId: Map<String, DeviceCapabilities> = emptyMap(),
    val activeProfileId: String = DeviceProfile.DEFAULT_PROFILE_ID,
    val selectionReason: ProfileSelectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
    val legacyMigrated: Boolean = false,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}
