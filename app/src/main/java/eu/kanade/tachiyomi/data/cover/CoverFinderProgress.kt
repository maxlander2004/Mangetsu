package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

enum class CoverRunState {
    IDLE,
    WAITING,
    RUNNING,
    STOPPED,
    FINISHED,
}

/**
 * Persisted state of one "Find missing covers" run.
 *
 * [checkedIds] holds the titles this run already handled, so Resume only works on the rest.
 * The list of missing covers is never read from here: it is built from the database.
 */
data class CoverRunProgress(
    val state: CoverRunState = CoverRunState.IDLE,
    val total: Int = 0,
    val checkedIds: Set<Long> = emptySet(),
    val ownSource: Int = 0,
    val otherSources: Int = 0,
    val databases: Int = 0,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val checked: Int get() = checkedIds.size

    fun canResume(): Boolean =
        state == CoverRunState.STOPPED && checkedIds.isNotEmpty() && (total == 0 || checked < total)

    fun isInterrupted(): Boolean = state == CoverRunState.STOPPED || state == CoverRunState.WAITING

    fun summary(missing: Int): String {
        val stateText = when (state) {
            CoverRunState.STOPPED -> "Stopped at $checked of $total."
            CoverRunState.FINISHED -> "Checked $checked of $total."
            CoverRunState.RUNNING -> "Running $checked/$total."
            CoverRunState.WAITING -> "Waiting to start."
            CoverRunState.IDLE -> "No run yet."
        }
        return "$stateText Found: own source $ownSource, other sources $otherSources, " +
            "databases $databases. Still missing: $missing."
    }
}

/** Pure rules for a run. Kept separate so they can be tested without Android. */
object CoverRunRules {
    /** Titles that still need a check in this run. */
    fun pendingIds(allIds: List<Long>, checked: Set<Long>, resume: Boolean): List<Long> {
        val unique = allIds.filter { it > 0L }
        return if (resume) unique.filter { it !in checked } else unique
    }

    /** The state to store when the user stops the run or the worker is cancelled. */
    fun stopped(progress: CoverRunProgress, now: Long): CoverRunProgress =
        progress.copy(state = CoverRunState.STOPPED, updatedAt = now)

    fun finished(progress: CoverRunProgress, total: Int, now: Long): CoverRunProgress =
        progress.copy(state = CoverRunState.FINISHED, total = total, updatedAt = now)
}

object CoverFinderProgressStore {
    private const val PREFS = "cover_finder_progress"
    private const val KEY = "progress"

    fun load(context: Context): CoverRunProgress {
        val text = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return CoverRunProgress()
        return runCatching { decode(text) }.getOrDefault(CoverRunProgress())
    }

    fun save(context: Context, progress: CoverRunProgress) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putString(KEY, encode(progress))
            }
        }
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            remove(KEY)
        }
    }

    fun encode(progress: CoverRunProgress): String {
        val ids = JSONArray()
        progress.checkedIds.forEach { ids.put(it) }
        return JSONObject()
            .put("state", progress.state.name)
            .put("total", progress.total)
            .put("ownSource", progress.ownSource)
            .put("otherSources", progress.otherSources)
            .put("databases", progress.databases)
            .put("startedAt", progress.startedAt)
            .put("updatedAt", progress.updatedAt)
            .put("checkedIds", ids)
            .toString()
    }

    fun decode(text: String): CoverRunProgress {
        val json = JSONObject(text)
        val arr = json.optJSONArray("checkedIds") ?: JSONArray()
        val ids = buildSet {
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i, 0L)
                if (id > 0L) add(id)
            }
        }
        return CoverRunProgress(
            state = runCatching { CoverRunState.valueOf(json.optString("state")) }
                .getOrDefault(CoverRunState.IDLE),
            total = json.optInt("total"),
            checkedIds = ids,
            ownSource = json.optInt("ownSource"),
            otherSources = json.optInt("otherSources"),
            databases = json.optInt("databases"),
            startedAt = json.optLong("startedAt"),
            updatedAt = json.optLong("updatedAt"),
        )
    }
}
