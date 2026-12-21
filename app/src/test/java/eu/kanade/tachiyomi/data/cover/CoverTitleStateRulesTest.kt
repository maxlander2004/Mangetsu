package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverTitleStateRulesTest {

    @Test
    fun notDoneMeansNoRecheck() {
        assertFalse(
            CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = false,
                missAttempts = 0,
                lastCheckedAt = 0L,
                now = 1000L,
            ),
        )
    }

    @Test
    fun doneWithNoMissesRechecks() {
        assertTrue(
            CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = true,
                missAttempts = 0,
                lastCheckedAt = 0L,
                now = 1000L,
            ),
        )
    }

    @Test
    fun underThresholdRechecks() {
        assertTrue(
            CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = true,
                missAttempts = 4,
                lastCheckedAt = 1000L,
                now = 2000L,
            ),
        )
    }

    @Test
    fun fiveMissesBacksOffWithin30Days() {
        val now = 10_000L
        val last = now - 1000L
        assertFalse(
            CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = true,
                missAttempts = 5,
                lastCheckedAt = last,
                now = now,
            ),
        )
    }

    @Test
    fun fiveMissesAllowsAfter30Days() {
        val now = 100_000L
        val last = now - CoverTitleStateRules.BACKOFF_MS - 1
        assertTrue(
            CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = true,
                missAttempts = 5,
                lastCheckedAt = last,
                now = now,
            ),
        )
    }

    @Test
    fun isMissingCover() {
        assertTrue(CoverTitleStateRules.isMissingCover(hasValidCover = false))
        assertFalse(CoverTitleStateRules.isMissingCover(hasValidCover = true))
    }

    @Test
    fun nextMissAttemptsIncrements() {
        assertEquals(3, CoverTitleStateRules.nextMissAttempts(2))
    }

    @Test
    fun refreshCap() {
        assertEquals(60, CoverTitleStateRules.REFRESH_CAP)
    }
}
