package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryUpdateCircuitBreakerTest {

    @Test
    fun pausesOnlyFailingSourceAfterFiveFailures() {
        val cb = LibraryUpdateCircuitBreaker()
        val sourceA = 1L
        val sourceB = 2L
        repeat(5) { cb.recordFailure(sourceA, "Connection refused") }
        assertTrue(cb.state(sourceA).paused)
        assertFalse(cb.state(sourceB).paused)
    }

    @Test
    fun nonFailureMessagesDoNotCount() {
        val cb = LibraryUpdateCircuitBreaker()
        repeat(5) { cb.recordFailure(1L, "HTTP 404 not on source") }
        // 404 contains "connection"? no; but isFailure checks 403/429/timeout/connection/refused.
        // 404 alone is not a breaker failure per spec? Spec includes connect/timeouts/403/429. 404 not included.
        assertFalse(cb.state(1L).paused)
    }

    @Test
    fun stopsSourceWhenOverSeventyPercentFail() {
        val cb = LibraryUpdateCircuitBreaker()
        val s = 1L
        repeat(10) { cb.recordVisit(s) }
        repeat(8) { cb.recordFailure(s, "Request timed out") }
        assertTrue(cb.shouldStop(s))
    }

    @Test
    fun successResetsConsecutiveFailures() {
        val cb = LibraryUpdateCircuitBreaker()
        repeat(4) { cb.recordFailure(1L, "timeout") }
        cb.recordSuccess(1L)
        repeat(4) { cb.recordFailure(1L, "timeout") }
        assertFalse(cb.state(1L).paused)
    }
}
