package eu.kanade.tachiyomi.data.library

/**
 * Pure rules that decide which library titles a library update visits.
 * Kept free of Android types so it is easy to unit test.
 */
enum class LibraryUpdateSkipReason {
    COMPLETED,
    HAS_UNREAD,
    NOT_STARTED,
    NOT_ALWAYS_UPDATE,
}

data class LibraryUpdateCandidate(
    val index: Int,
    val isLocal: Boolean,
    val isCompleted: Boolean,
    val unread: Int,
    val totalChapters: Int,
    val hasRead: Boolean,
    val alwaysUpdate: Boolean,
)

data class LibraryUpdateFilterResult(
    val toUpdate: List<LibraryUpdateCandidate>,
    val skipped: Map<LibraryUpdateCandidate, LibraryUpdateSkipReason>,
    val localSkipped: List<LibraryUpdateCandidate> = emptyList(),
)

object LibraryUpdateRules {
    const val MANGA_NON_COMPLETED = "manga_ongoing"
    const val MANGA_HAS_UNREAD = "manga_fully_read"
    const val MANGA_NON_READ = "manga_started"

    val DEFAULT_RESTRICTIONS: Set<String> = setOf(
        MANGA_HAS_UNREAD,
        MANGA_NON_COMPLETED,
        MANGA_NON_READ,
    )

    /**
     * @param isAuto true for the scheduled background job.
     * @param isManual true for a manual refresh.
     * @param onlyCaughtUp true when the user picked "Only titles that are caught up".
     */
    fun filter(
        candidates: List<LibraryUpdateCandidate>,
        restrictions: Set<String>,
        isAuto: Boolean,
        isManual: Boolean,
        onlyCaughtUp: Boolean = false,
    ): LibraryUpdateFilterResult {
        val toUpdate = mutableListOf<LibraryUpdateCandidate>()
        val skipped = linkedMapOf<LibraryUpdateCandidate, LibraryUpdateSkipReason>()
        val localSkipped = mutableListOf<LibraryUpdateCandidate>()

        for (candidate in candidates) {
            if (candidate.isLocal) {
                if (isAuto) {
                    // This prevents data loss if files are temporarily moved during a background job.
                    localSkipped.add(candidate)
                } else {
                    toUpdate.add(candidate)
                }
                continue
            }

            // A normal manual refresh ignores the skip rules and visits every non-local title.
            if (isManual && !onlyCaughtUp) {
                toUpdate.add(candidate)
                continue
            }

            val reason = when {
                MANGA_NON_COMPLETED in restrictions && candidate.isCompleted -> LibraryUpdateSkipReason.COMPLETED
                MANGA_HAS_UNREAD in restrictions && candidate.unread != 0 -> LibraryUpdateSkipReason.HAS_UNREAD
                MANGA_NON_READ in restrictions && candidate.totalChapters > 0 && !candidate.hasRead -> LibraryUpdateSkipReason.NOT_STARTED
                !candidate.alwaysUpdate -> LibraryUpdateSkipReason.NOT_ALWAYS_UPDATE
                else -> null
            }
            if (reason == null) {
                toUpdate.add(candidate)
            } else {
                skipped[candidate] = reason
            }
        }
        return LibraryUpdateFilterResult(toUpdate, skipped, localSkipped)
    }

    /**
     * Runs [repairCover] after [fetchChapters] even when the chapter fetch fails.
     * Returns the chapter result, or null when the fetch failed.
     */
    suspend fun <T> fetchWithCoverRepair(
        fetchChapters: suspend () -> T,
        repairCover: suspend () -> Unit,
    ): T? {
        return try {
            fetchChapters()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        } finally {
            try {
                repairCover()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    /** A cover needs repair when the URL is not an absolute http(s) URL or the file is missing/broken. */
    fun needsCoverRepair(thumbnailUrl: String?, coverFileExists: Boolean): Boolean {
        val url = thumbnailUrl?.trim().orEmpty()
        if (url.isEmpty()) return true
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return true
        return !coverFileExists
    }
}
