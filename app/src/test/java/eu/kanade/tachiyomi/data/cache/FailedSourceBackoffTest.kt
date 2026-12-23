package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FailedSourceBackoffTest {
    @Test
    fun `delay grows with failures`() {
        val b = FailedSourceBackoff(1000L, 100000L)
        assertEquals(0L, b.nextDelayMs(0))
        assertEquals(1000L, b.nextDelayMs(1))
        assertTrue(b.nextDelayMs(2) > 1000L)
    }

    @Test
    fun `skips within backoff window`() {
        val b = FailedSourceBackoff(1000L, 100000L)
        assertTrue(b.shouldSkip(0L, 1, 500L))
    }
}