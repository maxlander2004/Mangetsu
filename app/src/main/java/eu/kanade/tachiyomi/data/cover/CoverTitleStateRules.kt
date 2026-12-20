package eu.kanade.tachiyomi.data.cover

/**
 * Pure rules for the per-title cover state used by the restore fill and the
 * library-refresh re-check. Kept free of Android so they can be unit tested.
 */
object CoverTitleStateRules {
    /** Misses after which a title backs off to one re-check per 30 days. */
    const val BACKOFF_MISS_THRESHOLD = 5

    /** Backoff window once a title has missed [BACKOFF_MISS_THRESHOLD] times. */
    const val BACKOFF_MS = 30L * 24 * 60 * 60 * 1000L

    /** Maximum titles re-checked during one library refresh. */
    const val REFRESH_CAP = 30

    /**
     * Whether a refresh should re-check this title's cover.
     * Requires the restore fill to have run once, and respects backoff.
     */
    fun shouldRecheckOnRefresh(
        restoreFillDone: Boolean,
        missAttempts: Int,
        lastCheckedAt: Long,
        now: Long,
    ): Boolean {
        if (!restoreFillDone) return false
        if (missAttempts >= BACKOFF_MISS_THRESHOLD) {
            if (now - lastCheckedAt < BACKOFF_MS) return false
        }
        return true
    }

    /** A cover is missing when no valid image file exists for it. */
    fun isMissingCover(hasValidCover: Boolean): Boolean = !hasValidCover

    fun nextMissAttempts(current: Int): Int = current + 1

    /** Returns the time (ms) until the next allowed check, or 0 if allowed now. */
    fun msUntilNextCheck(missAttempts: Int, lastCheckedAt: Long, now: Long): Long {
        if (missAttempts < BACKOFF_MISS_THRESHOLD) return 0L
        val next = lastCheckedAt + BACKOFF_MS
        return (next - now).coerceAtLeast(0L)
    }
}
