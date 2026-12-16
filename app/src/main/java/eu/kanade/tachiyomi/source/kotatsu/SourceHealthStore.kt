package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context

object SourceHealthStore {
    private const val PREFS = "mangetsu_source_health"
    private const val KEY = "unhealthy_ids"

    /** A source that worked again clears its mark on the next request, and an old mark expires. */
    private const val TTL_MS = 30L * 60L * 1000L

    fun isUnhealthy(context: Context, sourceId: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val markedAt = prefs.getLong(sourceId.toString(), 0L)
        if (prefs.getStringSet(KEY, emptySet())?.contains(sourceId.toString()) == true) {
            // Old format without a time: drop it so stale labels from earlier builds go away.
            setUnhealthy(context, sourceId, false)
            return false
        }
        if (markedAt <= 0L) return false
        if (System.currentTimeMillis() - markedAt > TTL_MS) {
            setUnhealthy(context, sourceId, false)
            return false
        }
        return true
    }

    fun setUnhealthy(context: Context, sourceId: Long, unhealthy: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (unhealthy) {
            editor.putLong(sourceId.toString(), System.currentTimeMillis())
        } else {
            editor.remove(sourceId.toString())
        }
        // Remove stale entries stored as a plain set by older builds.
        val legacy = prefs.getStringSet(KEY, emptySet())
        if (!legacy.isNullOrEmpty()) editor.putStringSet(KEY, legacy - sourceId.toString())
        editor.apply()
    }
}
