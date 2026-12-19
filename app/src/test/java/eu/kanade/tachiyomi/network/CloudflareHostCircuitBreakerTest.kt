package eu.kanade.tachiyomi.network

import java.util.concurrent.atomic.AtomicLong
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareHostCircuitBreakerTest {

    @Test
    fun pausesAfterTwoConsecutiveFailuresAndResumesAfterTenMinutes() {
        val now = AtomicLong(1_000L)
        val breaker = CloudflareHostCircuitBreaker(clock = { now.get() })
        assertFalse(breaker.recordFailure("site.test"))
        assertTrue(breaker.recordFailure("site.test"))
        assertTrue(breaker.isPaused("site.test"))
        assertFalse(breaker.isPaused("other.test"))

        now.addAndGet(10L * 60L * 1000L - 1)
        assertTrue(breaker.isPaused("site.test"))
        now.addAndGet(1L)
        assertFalse(breaker.isPaused("site.test"))
    }

    @Test
    fun successResetsFailuresAndClearsPause() {
        val breaker = CloudflareHostCircuitBreaker()
        breaker.recordFailure("site.test")
        breaker.recordSuccess("site.test")
        assertFalse(breaker.recordFailure("site.test"))
        assertFalse(breaker.isPaused("site.test"))

        breaker.recordFailure("site.test")
        assertTrue(breaker.isPaused("site.test"))
        breaker.resume("site.test")
        assertFalse(breaker.isPaused("site.test"))
    }
}
