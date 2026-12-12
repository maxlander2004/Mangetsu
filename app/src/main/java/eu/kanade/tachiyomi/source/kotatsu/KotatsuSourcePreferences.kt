package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists the set of enabled Kotatsu parser keys (normalised source names)
 * so the active Sources tab and global search only include the parsers the
 * user opted into.
 */
class KotatsuSourcePreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabledSources(): Set<String> =
        prefs.getStringSet(KEY_ENABLED, emptySet()) ?: emptySet()

    fun isInitialized(): Boolean = prefs.getBoolean(KEY_INITIALIZED, false)

    /** Seeds the enabled set with every available source key on first launch. */
    fun initialize(keys: Set<String>) {
        if (isInitialized()) return
        prefs.edit()
            .putStringSet(KEY_ENABLED, keys)
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
    }

    fun enableAll(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_ENABLED, keys).putBoolean(KEY_INITIALIZED, true).apply()
    }

    fun disableAll() {
        prefs.edit().putStringSet(KEY_ENABLED, emptySet()).putBoolean(KEY_INITIALIZED, true).apply()
    }

    fun toggleSource(key: String, enabled: Boolean) {
        val current = enabledSources().toMutableSet()
        if (enabled) current.add(key) else current.remove(key)
        prefs.edit().putStringSet(KEY_ENABLED, current).apply()
    }

    fun isEnabled(key: String): Boolean {
        // Before initialisation every source is considered enabled.
        if (!isInitialized()) return true
        return key in enabledSources()
    }

    companion object {
        private const val PREFS = "mangetsu_kotatsu"
        private const val KEY_ENABLED = "enabled_source_keys"
        private const val KEY_INITIALIZED = "initialized"
    }
}