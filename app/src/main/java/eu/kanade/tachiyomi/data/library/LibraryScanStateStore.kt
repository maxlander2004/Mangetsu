package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.core.content.edit

/**
 * Per-title scan state that the database does not keep: which library titles failed their
 * last scan and why. A title with last_update == 0 has never been scanned.
 */
object LibraryScanStateStore {
    private const val PREFS = "library_scan_state"
    private const val KEY_FAILED = "failed_ids"
    private const val KEY_MESSAGE_PREFIX = "message_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // The library grid asks for this set for every tile it binds, so keep it in memory and
    // only re-read the preferences when the set actually changes.
    @Volatile
    private var cachedFailedIds: Set<Long>? = null

    fun failedIds(context: Context): Set<Long> {
        cachedFailedIds?.let { return it }
        synchronized(this) {
            cachedFailedIds?.let { return it }
            val ids = prefs(context).getStringSet(KEY_FAILED, emptySet()).orEmpty()
                .mapNotNull { it.toLongOrNull() }
                .toSet()
            cachedFailedIds = ids
            return ids
        }
    }

    /** Drops the in-memory copy; the next read loads the preferences again. */
    fun invalidate() {
        cachedFailedIds = null
    }

    fun isFailed(context: Context?, id: Long?): Boolean {
        if (context == null || id == null) return false
        return failedIds(context).contains(id)
    }

    fun message(context: Context, id: Long): String? =
        prefs(context).getString(KEY_MESSAGE_PREFIX + id, null)

    fun markFailed(context: Context, id: Long?, message: String?) {
        if (id == null) return
        val p = prefs(context)
        val ids = p.getStringSet(KEY_FAILED, emptySet()).orEmpty().toMutableSet()
        ids.add(id.toString())
        p.edit {
            putStringSet(KEY_FAILED, ids)
            putString(KEY_MESSAGE_PREFIX + id, message?.take(200) ?: "error")
        }
        invalidate()
    }

    fun markOk(context: Context, id: Long?) {
        if (id == null) return
        val p = prefs(context)
        val ids = p.getStringSet(KEY_FAILED, emptySet()).orEmpty()
        if (!ids.contains(id.toString())) return
        val updated = ids.toMutableSet().apply { remove(id.toString()) }
        p.edit {
            putStringSet(KEY_FAILED, updated)
            remove(KEY_MESSAGE_PREFIX + id)
        }
        invalidate()
    }

    fun clear(context: Context) {
        prefs(context).edit { clear() }
        invalidate()
    }
}
