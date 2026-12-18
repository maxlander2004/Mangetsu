package eu.kanade.tachiyomi.data.cover

/** Decides whether a found cover may replace the current one. */
object CoverWriteRules {
    fun canWrite(
        hasCustomCover: Boolean,
        currentOrigin: String?,
        currentCoverValid: Boolean,
        newOrigin: String,
    ): Boolean {
        // A user-chosen cover is never overwritten.
        if (hasCustomCover || currentOrigin == CoverOrigins.CUSTOM) return false
        // A good cover from the title's own source is never replaced by a database/other cover.
        if (currentCoverValid && currentOrigin == CoverOrigins.SOURCE) return false
        // A borrowed cover may be replaced when the title's own source works again.
        if (newOrigin == CoverOrigins.SOURCE) return true
        // Other sources and databases only fill a missing or broken cover.
        return !currentCoverValid
    }

    fun originLabel(origin: String?): String = when {
        origin == null || origin.isBlank() -> "Unknown"
        origin == CoverOrigins.SOURCE -> "source"
        origin == CoverOrigins.CUSTOM -> "gallery"
        origin.startsWith("other_source:") -> origin.removePrefix("other_source:")
        origin == "anilist" -> "AniList"
        origin == "mangadex" -> "MangaDex"
        origin == "kitsu" -> "Kitsu"
        origin == "jikan" -> "MyAnimeList"
        else -> origin
    }
}
