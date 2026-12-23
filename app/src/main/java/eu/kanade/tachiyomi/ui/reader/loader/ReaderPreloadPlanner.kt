package eu.kanade.tachiyomi.ui.reader.loader

object ReaderPreloadPlanner {
    fun pagesToPreload(totalPages: Int, currentPageIndex: Int, dataSaver: Boolean): Int {
        if (dataSaver) return 1
        return (totalPages - currentPageIndex - 1).coerceAtLeast(0)
    }
}