package io.github.ekansh116.uec.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.MappingPrefsSchema
import io.github.ekansh116.uec.mapping.NormalizedTrigger

/**
 * Minimal key-value storage abstraction allowing real JSON persistence and legacy migration
 * to be exercised identically on Android [SharedPreferences] and in pure JVM unit tests.
 */
interface ProfileKeyValueStore {
    fun contains(key: String): Boolean
    fun getString(key: String): String?
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putString(key: String, value: String)
}

class SharedPrefsKeyValueStore(
    private val prefs: SharedPreferences,
) : ProfileKeyValueStore {
    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)
    override fun putString(key: String, value: String) {
        prefs.edit { putString(key, value) }
    }
}

class InMemoryKeyValueStore(
    initialEntries: Map<String, Any?> = emptyMap(),
) : ProfileKeyValueStore {
    private val map = linkedMapOf<String, Any?>().apply { putAll(initialEntries) }

    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getString(key: String): String? = map[key] as? String
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        (map[key] as? Boolean) ?: defaultValue

    override fun putString(key: String, value: String) {
        map[key] = value
    }

    fun snapshotRaw(): Map<String, Any?> = map.toMap()
}

interface DeviceProfileStorage {
    fun load(nowMs: Long): DeviceProfileStoreSnapshot
    fun save(snapshot: DeviceProfileStoreSnapshot)
}

class InMemoryDeviceProfileStorage(
    initialSnapshot: DeviceProfileStoreSnapshot? = null,
) : DeviceProfileStorage {
    private var current: DeviceProfileStoreSnapshot? = initialSnapshot

    override fun load(nowMs: Long): DeviceProfileStoreSnapshot {
        val existing = current
        if (existing != null) return normalizeSnapshot(existing, nowMs)
        val created = createInitialSnapshot(
            legacyConfig = null,
            nowMs = nowMs,
        )
        current = created
        return created
    }

    override fun save(snapshot: DeviceProfileStoreSnapshot) {
        current = snapshot
    }
}

/**
 * Persists device profiles, capabilities, and active selection in dedicated `uec_device_profiles`
 * storage and migrates legacy global `uec_mappings` settings on first run.
 */
class PersistedDeviceProfileStorage(
    private val profileStore: ProfileKeyValueStore,
    private val legacyMappingStore: ProfileKeyValueStore? = null,
) : DeviceProfileStorage {

    constructor(context: Context) : this(
        profileStore = SharedPrefsKeyValueStore(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ),
        legacyMappingStore = SharedPrefsKeyValueStore(
            context.applicationContext.getSharedPreferences(MappingPrefsSchema.PREFS_NAME, Context.MODE_PRIVATE)
        ),
    )

    override fun load(nowMs: Long): DeviceProfileStoreSnapshot {
        val rawJson = profileStore.getString(KEY_PROFILE_STORE_JSON)
        val decoded = ProfileJsonCodec.decodeSnapshot(rawJson)
        if (decoded != null) {
            val normalized = normalizeSnapshot(decoded, nowMs)
            if (normalized != decoded) {
                save(normalized)
            }
            return normalized
        }

        val migratedLegacyConfig = readLegacyConfigurationIfPresent()
        val initial = createInitialSnapshot(
            legacyConfig = migratedLegacyConfig,
            nowMs = nowMs,
        )
        save(initial)
        return initial
    }

    override fun save(snapshot: DeviceProfileStoreSnapshot) {
        val normalized = snapshot.copy(schemaVersion = DeviceProfileStoreSnapshot.CURRENT_SCHEMA_VERSION)
        profileStore.putString(KEY_PROFILE_STORE_JSON, ProfileJsonCodec.encodeSnapshot(normalized))
    }

    private fun readLegacyConfigurationIfPresent(): MappingConfiguration? {
        val legacy = legacyMappingStore ?: return null
        val hasLegacyKeys = legacy.contains(MappingPrefsSchema.KEY_ENABLED) ||
            NormalizedTrigger.entries.any { legacy.contains(MappingPrefsSchema.keyForTrigger(it)) }
        if (!hasLegacyKeys) return null

        return MappingPrefsSchema.loadFrom(
            getBoolean = { key, default -> legacy.getBoolean(key, default) },
            getString = { key -> legacy.getString(key) },
        )
    }

    companion object {
        internal const val PREFS_NAME = "uec_device_profiles"
        internal const val KEY_PROFILE_STORE_JSON = "profile_store_v1"
    }
}

internal fun createInitialSnapshot(
    legacyConfig: MappingConfiguration?,
    nowMs: Long,
): DeviceProfileStoreSnapshot {
    val defaultProfile = DeviceProfile.createDefaultFallback(
        mappingConfig = legacyConfig ?: MappingConfiguration(),
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
        origin = if (legacyConfig != null) ProfileOrigin.MIGRATED_LEGACY else ProfileOrigin.BUILTIN_DEFAULT,
    )
    return DeviceProfileStoreSnapshot(
        schemaVersion = DeviceProfileStoreSnapshot.CURRENT_SCHEMA_VERSION,
        profiles = listOf(defaultProfile),
        capabilitiesByProfileId = mapOf(defaultProfile.id to DeviceCapabilities.empty()),
        activeProfileId = defaultProfile.id,
        selectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
        legacyMigrated = true,
    )
}

internal fun normalizeSnapshot(
    snapshot: DeviceProfileStoreSnapshot,
    nowMs: Long,
): DeviceProfileStoreSnapshot {
    val dedupedProfiles = mutableListOf<DeviceProfile>()
    val seenIds = hashSetOf<String>()
    for (profile in snapshot.profiles) {
        if (seenIds.add(profile.id)) {
            dedupedProfiles += profile
        }
    }

    val existingDefault = dedupedProfiles.firstOrNull {
        it.isDefaultFallback || it.id == DeviceProfile.DEFAULT_PROFILE_ID
    }
    val normalizedProfiles = if (existingDefault != null) {
        dedupedProfiles.map { profile ->
            if (profile.id == existingDefault.id) {
                profile.copy(
                    id = DeviceProfile.DEFAULT_PROFILE_ID,
                    isDefaultFallback = true,
                    deviceIdentity = null,
                )
            } else {
                profile.copy(isDefaultFallback = false)
            }
        }
    } else {
        listOf(DeviceProfile.createDefaultFallback(createdAtMs = nowMs)) + dedupedProfiles
    }

    val validIds = normalizedProfiles.map { it.id }.toSet()
    val resolvedActiveId = snapshot.activeProfileId.takeIf { it in validIds }
        ?: DeviceProfile.DEFAULT_PROFILE_ID

    val resolvedReason = if (resolvedActiveId == DeviceProfile.DEFAULT_PROFILE_ID &&
        snapshot.activeProfileId !in validIds
    ) {
        ProfileSelectionReason.DEFAULT_FALLBACK
    } else {
        snapshot.selectionReason
    }

    val normalizedCaps = linkedMapOf<String, DeviceCapabilities>()
    normalizedProfiles.forEach { profile ->
        normalizedCaps[profile.id] = snapshot.capabilitiesByProfileId[profile.id] ?: DeviceCapabilities.empty()
    }

    return snapshot.copy(
        schemaVersion = DeviceProfileStoreSnapshot.CURRENT_SCHEMA_VERSION,
        profiles = normalizedProfiles,
        capabilitiesByProfileId = normalizedCaps,
        activeProfileId = resolvedActiveId,
        selectionReason = resolvedReason,
    )
}
