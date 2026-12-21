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
    const val REFRESH_CAP = 60

    /**
     * Whether a refresh should re-check this title's cover.
     * Requires the restore fill to have run once, and respects backoff.
     */
    const val DAY_MS = 24L * 60 * 60 * 1000L

    fun shouldRecheckOnRefresh(
        restoreFillDone: Boolean,
        missAttempts: Int,
        lastCheckedAt: Long,
        now: Long,
        hasValidCover: Boolean = true,
    ): Boolean {
        // A title with NO usable cover and not attempted in the last 24 h is always
        // eligible, regardless of earlier done/gave-up marks.
        if (!hasValidCover && (lastCheckedAt == 0L || now - lastCheckedAt >= DAY_MS)) {
            return true
        }
        if (!restoreFillDone) return false
        if (missAttempts >= BACKOFF_MISS_THRESHOLD && now - lastCheckedAt < BACKOFF_MS) {
            return false
        }
        return true
    }

    /** A cover is missing when no valid image file exists for it. */
    fun isMissingCover(hasValidCover: Boolean): Boolean = !hasValidCover

    fun nextMissAttempts(current: Int): Int = current + 1
}
