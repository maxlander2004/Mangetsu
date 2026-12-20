package eu.kanade.tachiyomi.network

import android.content.Context
import android.content.SharedPreferences

class HostUserAgentStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("host_user_agent_store", Context.MODE_PRIVATE)

    fun currentPreset(host: String): UserAgentPreset {
        val name = prefs.getString("preset_$host", null)
        return runCatching { UserAgentPreset.valueOf(name!!) }.getOrDefault(UserAgentPreset.WEBVIEW_NATIVE)
    }

    fun save(host: String, preset: UserAgentPreset) {
        prefs.edit()
            .putString("preset_$host", preset.name)
            .putLong("time_$host", System.currentTimeMillis())
            .apply()
    }

    fun forget(host: String) {
        prefs.edit().remove("preset_$host").remove("time_$host").apply()
    }

    fun forgetAll() {
        prefs.edit().clear().apply()
    }

    fun currentEntry(context: Context, host: String, parserUa: String? = null): UserAgentEntry {
        return UserAgentPool.build(context, currentPreset(host), parserUa)
    }
}