package eu.kanade.tachiyomi.util.chapter

/**
 * Decides whether a chapter sync counts as a "first import" (restore or empty
 * library), so its chapters are not reported as new chapters.
 *
 * Only an empty database counts as an import when the title was added or
 * restored within the last [recentDays] days, or when a pending Kotatsu read
 * anchor exists. Otherwise a title that simply had zero chapters (for example
 * because an earlier fetch failed) is treated as getting real new chapters.
 */
object ChapterImportPolicy {
    fun isInitialImport(
        isInitialImport: Boolean,
        dbEmpty: Boolean,
        pendingAnchor: Boolean,
        dateAdded: Long,
        now: Long,
        recentDays: Int = 30,
    ): Boolean {
        if (isInitialImport) return true
        if (pendingAnchor) return true
        if (!dbEmpty) return false
        val thirtyDaysMs = recentDays.toLong() * 24 * 60 * 60 * 1000
        return dateAdded > 0L && (now - dateAdded) <= thirtyDaysMs
    }
}