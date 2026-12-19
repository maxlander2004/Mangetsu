package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import java.net.UnknownHostException

object SourceHealthStore {
    private const val PREFS = "mangetsu_source_health"
    private const val KEY = "unhealthy_ids"

    /** A source that worked again clears its mark on the next request, and an old mark expires. */
    private const val TTL_MS = 30L * 60L * 1000L

    /**
     * Decides whether an error means the source itself is out of service.
     *
     * Tightened rules (to avoid falsely marking working sources):
     * - host resolution failure only when the device has network (domain gone/moved);
     * - HTTP 404 / 410 (resource gone).
     * Transient errors (timeout, 5xx, Cloudflare challenge, single manga removals) do NOT
     * mark the source, so a working source is not labelled "not working right now".
     */
    fun isSourceDown(
        error: Throwable,
        networkAvailable: Boolean,
        repeatedDnsFailure: Boolean = false,
        dohFallbackFailed: Boolean = true,
        controlHostResolved: Boolean = true,
    ): Boolean {
        val isHostResolution = error is UnknownHostException ||
            error.cause is UnknownHostException ||
            error.message.orEmpty().contains("Unable to resolve host", ignoreCase = true)
        if (isHostResolution) {
            // A single DNS glitch never marks the source. Only the strict rule does.
            if (!networkAvailable) return false
            return repeatedDnsFailure && dohFallbackFailed && controlHostResolved
        }
        // Check the cause chain too.
        error.cause?.let { cause ->
            if (isSourceDown(cause, networkAvailable)) return true
        }
        val msg = error.message.orEmpty()
        // HTTP 404 / 410 only. Use word boundaries to avoid matching other codes.
        if (Regex("\\b404\\b").containsMatchIn(msg)) return true
        if (Regex("\\b410\\b").containsMatchIn(msg)) return true
        return false
    }

    fun attentionMessage(context: Context, sourceId: Long): String? {
        if (!isUnhealthy(context, sourceId)) return null
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("attention_$sourceId", null)
    }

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

    fun setUnhealthy(context: Context, sourceId: Long, unhealthy: Boolean, message: String? = null) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (unhealthy) {
            editor.putLong(sourceId.toString(), System.currentTimeMillis())
            editor.putString("attention_$sourceId", message ?: "Some titles failed to refresh")
        } else {
            editor.remove(sourceId.toString())
            editor.remove("attention_$sourceId")
        }
        // Remove stale entries stored as a plain set by older builds.
        val legacy = prefs.getStringSet(KEY, emptySet())
        if (!legacy.isNullOrEmpty()) editor.putStringSet(KEY, legacy - sourceId.toString())
        editor.apply()
    }
}