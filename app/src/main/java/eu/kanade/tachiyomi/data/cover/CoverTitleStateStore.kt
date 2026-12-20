package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.core.content.edit

/**
 * Per-title cover state persisted in SharedPreferences (no DB migration).
 * Keys are namespaced by manga id so there is no schema risk.
 */
class CoverTitleStateStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class State(
        val restoreFillDone: Boolean = false,
        val missAttempts: Int = 0,
        val checkedAt: Long = 0L,
    )

    fun get(mangaId: Long): State {
        val p = prefs
        return State(
            restoreFillDone = p.getBoolean(key(mangaId, "done"), false),
            missAttempts = p.getInt(key(mangaId, "miss"), 0),
            checkedAt = p.getLong(key(mangaId, "checked"), 0L),
        )
    }

    fun setRestoreFillDone(mangaId: Long, done: Boolean = true) {
        prefs.edit { putBoolean(key(mangaId, "done"), done) }
    }

    fun recordAttempt(mangaId: Long, found: Boolean, now: Long = System.currentTimeMillis()) {
        prefs.edit {
            putLong(key(mangaId, "checked"), now)
            if (!found) {
                val cur = prefs.getInt(key(mangaId, "miss"), 0)
                putInt(key(mangaId, "miss"), CoverTitleStateRules.nextMissAttempts(cur))
            } else {
                putInt(key(mangaId, "miss"), 0)
            }
        }
    }

    fun markAllRestoreFillDone(ids: Collection<Long>) {
        prefs.edit { ids.forEach { putBoolean(key(it, "done"), true) } }
    }

    private fun key(id: Long, field: String): String = "cover_$id" + "_" + field

    companion object {
        private const val PREFS = "cover_title_state"
    }
}
