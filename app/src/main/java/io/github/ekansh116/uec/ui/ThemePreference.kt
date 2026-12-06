package io.github.ekansh116.uec.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * User-selectable appearance mode stored separately from gesture mappings.
 */
enum class ThemePreference(val label: String, val subtitle: String) {
    SYSTEM("System", "Follow device appearance"),
    LIGHT("Light", "Warm archival paper palette"),
    DARK("Dark", "Matte obsidian palette"),
}

interface ThemePreferenceStorage {
    fun load(): ThemePreference
    fun save(preference: ThemePreference)
}

class InMemoryThemePreferenceStorage(
    private var current: ThemePreference = ThemePreference.SYSTEM,
) : ThemePreferenceStorage {
    override fun load(): ThemePreference = current
    override fun save(preference: ThemePreference) {
        current = preference
    }
}

class SharedPrefsThemePreferenceStorage(context: Context) : ThemePreferenceStorage {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): ThemePreference {
        val raw = prefs.getString(KEY_THEME_PREF, null) ?: return ThemePreference.SYSTEM
        return ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.SYSTEM
    }

    override fun save(preference: ThemePreference) {
        prefs.edit { putString(KEY_THEME_PREF, preference.name) }
    }

    companion object {
        private const val PREFS_NAME = "uec_ui_preferences"
        private const val KEY_THEME_PREF = "theme_preference"
    }
}
