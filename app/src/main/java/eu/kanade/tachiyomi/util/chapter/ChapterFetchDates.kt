package eu.kanade.tachiyomi.util.chapter

import java.util.Calendar
import java.util.Date

/**
 * The fetch dates assigned to chapters.
 *
 * The Updates tab groups chapters by the day of [Chapter.date_fetch], so these
 * helpers decide which day a chapter lands on. They only ever return timestamps;
 * no label is ever stored.
 */
object ChapterFetchDates {
    const val INITIAL_IMPORT_UPDATES_WINDOW_DAYS = 30
    const val RECENT_UPLOAD_DAYS = 3
    const val DAY_MS = 24L * 60L * 60L * 1000L

    fun initialBase(now: Long, dateAdded: Long): Long =
        if (dateAdded in 1..now) dateAdded else now

    /** Every value stays below [base], and stays unique so the order is stable. */
    fun initialFetch(base: Long, remaining: Int): Long = base - remaining

    /** Backwards-compatible overload. */
    fun initialFetch(base: Long, remaining: Long): Long = base - remaining.toInt()

    fun clamp(value: Long, minValue: Long, maxValue: Long): Long =
        value.coerceIn(minValue, maxValue)

    fun isWithinInitialWindow(dateUpload: Long, now: Long, windowDays: Int = INITIAL_IMPORT_UPDATES_WINDOW_DAYS): Boolean {
        if (dateUpload <= 0L) return true
        val windowMs = windowDays.toLong() * DAY_MS
        return now - dateUpload in 0L..windowMs
    }

    /**
     * Fetch date for a chapter that should show in Updates during an initial
     * import. Returns a value below [dateAdded] (hidden) when the release date
     * is outside the 30 day window, so the chapter does not flood Updates.
     */
    fun initialShownFetch(
        now: Long,
        dateAdded: Long,
        dateUpload: Long,
        remaining: Int,
        windowDays: Int = INITIAL_IMPORT_UPDATES_WINDOW_DAYS,
    ): Long {
        if (dateUpload <= 0L) {
            // Fall back to a recent "now - small offset" stamp.
            return now - remaining
        }
        if (!isWithinInitialWindow(dateUpload, now, windowDays)) {
            return initialFetch(initialBase(now, dateAdded), remaining)
        }
        val min = if (dateAdded in 1..now) dateAdded + 1 else 1L
        val max = now
        return clamp(dateUpload, min, max) + remaining
    }

    /** Convenience overload that never returns null: out-of-window chapters stay hidden. */
    fun initialFetch(
        now: Long,
        dateAdded: Long,
        dateUpload: Long,
        remaining: Int,
        windowDays: Int = INITIAL_IMPORT_UPDATES_WINDOW_DAYS,
    ): Long = initialShownFetch(now, dateAdded, dateUpload, remaining, windowDays)

    /**
     * Fetch date for a real chapter found by a later library update. When the
     * source gives a release date within the last 3 days, the grouping day
     * follows that release date; otherwise it stays on the fetch day.
     */
    fun newFetch(now: Long, remaining: Int, dateUpload: Long): Long {
        val recentMs = RECENT_UPLOAD_DAYS.toLong() * DAY_MS
        return if (dateUpload > 0L && now - dateUpload in 0L..recentMs) {
            dateUpload + remaining
        } else {
            now + remaining
        }
    }

    /** Midnight of the given timestamp in the phone's local time zone. */
    fun midnight(time: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = time
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    // Aliases kept for callers that prefer a different name.
    fun initialUpdateFetch(now: Long, dateAdded: Long, dateUpload: Long, remaining: Int, windowDays: Int = INITIAL_IMPORT_UPDATES_WINDOW_DAYS): Long =
        initialShownFetch(now, dateAdded, dateUpload, remaining, windowDays)

    fun newChapterFetch(now: Long, remaining: Int, dateUpload: Long): Long = newFetch(now, remaining, dateUpload)

    fun fetchForNewChapter(now: Long, remaining: Int, dateUpload: Long): Long = newFetch(now, remaining, dateUpload)
}
