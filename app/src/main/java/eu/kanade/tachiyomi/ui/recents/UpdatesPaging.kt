package eu.kanade.tachiyomi.ui.recents

import java.util.Calendar

/**
 * Rules for the days that the Updates screen loads and for the load of older pages.
 *
 * The list is sorted by the fetch time of the chapter, newest first. The first load must hold
 * today and yesterday, whatever the number of chapters. Older days load only when the user
 * scrolls to the end of what is already on screen.
 */
object UpdatesPaging {

    /** Rows read per page. Same value as [RecentsPresenter.ENDLESS_LIMIT]. */
    const val PAGE_LIMIT = RecentsPresenter.ENDLESS_LIMIT

    /** Upper limit for the reads of the first load, so a busy library cannot read forever. */
    const val MAX_INITIAL_PAGES = 20

    /** True when [fetchTimes] has at least one chapter from yesterday. */
    fun coversTodayAndYesterday(fetchTimes: Collection<Long>, now: Long): Boolean {
        val startOfToday = startOfDay(now)
        val startOfYesterday = startOfDay(startOfToday - 1)
        return fetchTimes.any { it in startOfYesterday until startOfToday }
    }

    /**
     * True when the first load must read one more page: the page was full, the cap is not
     * reached, and yesterday is not covered yet.
     */
    fun shouldLoadMoreInitialPages(
        pagesFetched: Int,
        pageSize: Int,
        pageLimit: Int,
        fetchTimes: Collection<Long>,
        now: Long,
    ): Boolean {
        if (pagesFetched >= MAX_INITIAL_PAGES) return false
        if (pageSize < pageLimit) return false
        if (fetchTimes.isEmpty()) return false
        val oldest = fetchTimes.minOrNull() ?: return false
        val startOfToday = startOfDay(now)
        val startOfYesterday = startOfDay(startOfToday - 1)
        // Keep paging only while the whole page is still today or yesterday.
        return oldest >= startOfYesterday
    }

    /**
     * True when a new page may load. The user must scroll down again after the previous page,
     * so a page that arrives never starts the load of the next page by itself.
     */
    fun shouldRequestNextPage(finished: Boolean, userScrolledDownAgain: Boolean): Boolean =
        !finished && userScrolledDownAgain

    /** Adds the new page below the items already loaded. Earlier items keep their place. */
    fun <T> appendPage(loaded: List<T>, page: List<T>): List<T> = loaded + page

    /** Start of the day that contains [time], in milliseconds. */
    fun startOfDay(time: Long): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = time
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }
}
