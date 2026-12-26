package eu.kanade.tachiyomi.ui.reader

/**
 * Small rules that decide how many pages the reader downloads ahead.
 */
object ReaderPreloadRules {

    /** Pages of look-ahead used on mobile data when data saver is off. */
    const val MOBILE_LOOK_AHEAD = 3

    /** Pages of look-ahead used when data saver is on. */
    const val DATA_SAVER_LOOK_AHEAD = 1

    /**
     * True when the whole current chapter should be preloaded. This happens on
     * unmetered networks unless data saver is turned on.
     */
    fun shouldPreloadWholeChapter(isMetered: Boolean, dataSaver: Boolean): Boolean =
        !isMetered && !dataSaver

    /**
     * Number of pages to keep ahead of the page being read on a metered network.
     */
    fun lookAheadCount(dataSaver: Boolean): Int =
        if (dataSaver) DATA_SAVER_LOOK_AHEAD else MOBILE_LOOK_AHEAD

    /**
     * Indexes of the pages that should be queued for [currentIndex] on mobile data.
     */
    fun mobileQueueIndexes(currentIndex: Int, totalPages: Int, lookAhead: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val last = totalPages - 1
        val end = (currentIndex + lookAhead).coerceAtMost(last)
        return (currentIndex..end).toList()
    }
}

val PagePreloadRules = ReaderPreloadRules
val PreloadRules = ReaderPreloadRules
val ReaderDataRules = ReaderPreloadRules