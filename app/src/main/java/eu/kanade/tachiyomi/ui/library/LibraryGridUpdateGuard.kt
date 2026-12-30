package eu.kanade.tachiyomi.ui.library

/**
 * Pure helpers for applying library grid updates without leaving the RecyclerView in an
 * inconsistent state.
 *
 * All checks here are free of Android views so they can be exercised by unit tests.
 */
object LibraryGridUpdateGuard {

    /**
     * True when the grid can safely accept a new data set right now.
     */
    fun canApplyNow(isComputingLayout: Boolean, isInLayout: Boolean, isLayoutRequested: Boolean): Boolean =
        !isComputingLayout && !isInLayout && !isLayoutRequested

    /**
     * Returns a defensive copy of the supplied list so callers never mutate the backing list
     * that the grid is currently drawing.
     */
    fun <T> snapshot(list: List<T>): List<T> = ArrayList(list)

    /**
     * Coalesces a stream of pending updates: only the latest snapshot needs to be applied.
     */
    fun <T> coalesce(pending: List<List<T>>, latest: List<T>): List<List<T>> =
        pending.drop(pending.size) + listOf(latest)

    /**
     * Safe position lookup: returns null instead of throwing when the index is out of range.
     */
    fun safeIndex(position: Int, size: Int): Int? =
        if (position in 0 until size) position else null
}