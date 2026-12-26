package eu.kanade.tachiyomi.util.chapter

/**
 * Rules for keeping the fetch date of a chapter that is replaced during a
 * source refresh, so old chapters do not look new in Updates.
 */
object ChapterReplacementDates {

    data class DeletedChapter(
        val chapterNumber: Float,
        val url: String,
        val name: String,
        val dateFetch: Long,
    )

    fun matches(
        newChapterNumber: Float,
        newUrl: String,
        newName: String,
        old: DeletedChapter,
    ): Boolean {
        if (newChapterNumber > 0f && old.chapterNumber == newChapterNumber) return true
        if (newUrl.isNotBlank() && old.url == newUrl) return true
        if (newName.isNotBlank() && old.name == newName) return true
        if (newName.isNotBlank() && old.name.isNotBlank() &&
            normalizeName(newName) == normalizeName(old.name)
        ) return true
        return false
    }

    /**
     * Returns the fetch date to keep for a newly added chapter that replaces an
     * old deleted one, or null when there is no match.
     */
    fun preservedDateFetch(
        newChapterNumber: Float,
        newUrl: String,
        newName: String,
        deletedChapters: List<DeletedChapter>,
    ): Long? =
        deletedChapters
            .filter { matches(newChapterNumber, newUrl, newName, it) && it.dateFetch > 0L }
            .minByOrNull { it.dateFetch }
            ?.dateFetch

    private fun normalizeName(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]"), "")
}

val ChapterReplacement = ChapterReplacementDates