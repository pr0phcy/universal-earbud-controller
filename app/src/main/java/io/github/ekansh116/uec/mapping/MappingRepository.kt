package io.github.ekansh116.uec.mapping

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface MappingStorage {
    fun load(): MappingConfiguration
    fun save(configuration: MappingConfiguration)
}

/**
 * Immutable snapshot pairing the active mapping table with optional profile identity context
 * for lock-free hot-path reads in [GestureMappingEngine].
 */
data class ActiveMappingSnapshot(
    val profileId: String? = null,
    val profileName: String? = null,
    val configuration: MappingConfiguration = MappingConfiguration(),
)

internal object MappingPrefsSchema {
    const val PREFS_NAME = "uec_mappings"
    const val KEY_ENABLED = "mapping_enabled"

    fun keyForTrigger(trigger: NormalizedTrigger): String = "trigger_${trigger.name}"

    fun loadFrom(
        getBoolean: (key: String, default: Boolean) -> Boolean,
        getString: (key: String) -> String?,
    ): MappingConfiguration {
        val enabled = getBoolean(KEY_ENABLED, true)
        val defaults = MappingConfiguration.defaultMappings()
        val loaded = NormalizedTrigger.entries.associateWith { trigger ->
            val storedName = getString(keyForTrigger(trigger))
            val parsed = storedName?.let { name ->
                MappedActionType.entries.firstOrNull { it.name == name }
            }
            parsed ?: defaults.getValue(trigger)
        }
        return MappingConfiguration(isEnabled = enabled, mappings = loaded)
    }
}

class InMemoryMappingStorage(
    private var current: MappingConfiguration = MappingConfiguration(),
) : MappingStorage {
    override fun load(): MappingConfiguration = current
    override fun save(configuration: MappingConfiguration) {
        current = configuration
    }
}

class SharedPrefsMappingStorage(context: Context) : MappingStorage {
    private val prefs: SharedPreferences = context.getSharedPreferences(MappingPrefsSchema.PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): MappingConfiguration = MappingPrefsSchema.loadFrom(
        getBoolean = { key, default -> prefs.getBoolean(key, default) },
        getString = { key -> prefs.getString(key, null) },
    )

    override fun save(configuration: MappingConfiguration) {
        prefs.edit().apply {
            putBoolean(MappingPrefsSchema.KEY_ENABLED, configuration.isEnabled)
            NormalizedTrigger.entries.forEach { trigger ->
                putString(MappingPrefsSchema.keyForTrigger(trigger), configuration.actionFor(trigger).name)
            }
            // Apply asynchronously off the main thread; SharedPreferences updates in-memory cache immediately.
            apply()
        }
    }
}

/**
 * Thread-safe, local-first configuration repository backing [GestureMappingEngine] and the UI.
 */
class MappingRepository(
    private val storage: MappingStorage = InMemoryMappingStorage(),
) {
    private val lock = Any()
    private val _configuration = MutableStateFlow(storage.load())
    val configuration: StateFlow<MappingConfiguration> = _configuration.asStateFlow()

    // StateFlow.value is volatile; lock-free read avoids contention on the media-button hot path.
    fun currentSnapshot(): MappingConfiguration = _configuration.value

    fun setMappingEnabled(enabled: Boolean) {
        synchronized(lock) {
            val updated = _configuration.value.copy(isEnabled = enabled)
            storage.save(updated)
            _configuration.value = updated
        }
    }

    fun setMapping(trigger: NormalizedTrigger, action: MappedActionType) {
        synchronized(lock) {
            val updatedMap = _configuration.value.mappings.toMutableMap().apply {
                put(trigger, action)
            }
            val updated = _configuration.value.copy(mappings = updatedMap)
            storage.save(updated)
            _configuration.value = updated
        }
    }

    fun resetDefaults() {
        synchronized(lock) {
            val updated = MappingConfiguration()
            storage.save(updated)
            _configuration.value = updated
        }
    }

    /**
     * Updates the in-memory active mapping snapshot (for example when switching device profiles)
     * without overwriting legacy global preferences.
     */
    internal fun replaceActiveSnapshot(configuration: MappingConfiguration) {
        synchronized(lock) {
            if (_configuration.value != configuration) {
                _configuration.value = configuration
            }
        }
    }

    companion object {
        @Volatile
        private var instance: MappingRepository? = null

        fun getInstance(context: Context): MappingRepository {
            return instance ?: synchronized(this) {
                instance ?: MappingRepository(SharedPrefsMappingStorage(context.applicationContext)).also {
                    instance = it
                }
            }
        }
    }
}
