package eu.kanade.tachiyomi.network

import android.content.Context
import co.touchlab.kermit.Logger

/** In-memory log of recent cover loads, included in Dump crash logs when enabled. */
object CoverLoadLog {
    private const val MAX_ENTRIES = 300
    private val entries = ArrayDeque<String>()

    /** Enable/disable is persisted in SharedPreferences (default off). */
    fun enabled(context: Context): Boolean {
        return try {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(KEY_ENABLED, false)
        } catch (e: Throwable) {
            false
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        try {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .edit().putBoolean(KEY_ENABLED, enabled).apply()
        } catch (e: Throwable) {
            // ignore
        }
    }

    fun record(
        source: String,
        host: String,
        queueWaitMs: Long,
        dnsConnectMs: Long,
        ttfbMs: Long,
        downloadMs: Long,
        decodeMs: Long,
        status: Int,
        fromCache: Boolean,
    ) {
        val line = "COVER source=$source host=$host queueWait=${queueWaitMs}ms dnsConnect=${dnsConnectMs}ms ttfb=${ttfbMs}ms download=${downloadMs}ms decode=${decodeMs}ms status=$status fromCache=$fromCache"
        Logger.d { line }
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun text(): String = synchronized(entries) { entries.joinToString("\n") }

    fun summary(): String {
        val snapshot = synchronized(entries) { entries.toList() }
        if (snapshot.isEmpty()) return "no cover loads recorded"
        var total = 0L
        var cacheHits = 0
        for (line in snapshot) {
            total++
            if (line.contains("fromCache=true")) cacheHits++
        }
        return "cover loads=${snapshot.size} cacheHits=$cacheHits (of ${total})"
    }

    fun clear() = synchronized(entries) { entries.clear() }

    private const val PREFS_NAME = "cover_load_log"
    private const val KEY_ENABLED = "log_cover_loading"
}
