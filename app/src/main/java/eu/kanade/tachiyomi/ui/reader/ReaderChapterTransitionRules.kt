package eu.kanade.tachiyomi.ui.reader

/**
 * Small rules used by the reader when moving from one chapter to the next.
 */
object ReaderChapterTransitionRules {

    /**
     * True when the reader has reached the last page of the current chapter and may
     * move into the next chapter.
     */
    fun reachedLastPage(currentPageIndex: Int, totalPages: Int): Boolean =
        totalPages > 0 && currentPageIndex >= totalPages - 1

    /**
     * Returns the index of [chapterId] in [chapterIds], or -1 when it is missing.
     */
    fun indexOfChapter(chapterIds: List<Long>, chapterId: Long): Int =
        chapterIds.indexOf(chapterId)
}
