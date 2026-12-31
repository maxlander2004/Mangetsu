package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareHostStateTest {

    @Test
    fun needsCheckIsSetAndCleared() {
        val host = "example.com"
        CloudflareHostState.clear(host)
        assertFalse(CloudflareHostState.needsCheck(host))
        CloudflareHostState.markNeedsCheck(host)
        assertTrue(CloudflareHostState.needsCheck(host))
        CloudflareHostState.clearNeedsCheck(host)
        assertFalse(CloudflareHostState.needsCheck(host))
    }

    @Test
    fun checkPageShownAtMostOncePerVisit() {
        val host = "visit.example"
        CloudflareHostState.resetVisit(host)
        assertTrue(CloudflareHostState.markShownThisVisit(host))
        assertFalse(CloudflareHostState.markShownThisVisit(host))
        assertTrue(CloudflareHostState.hasShownThisVisit(host))
        CloudflareHostState.resetVisit(host)
        assertFalse(CloudflareHostState.hasShownThisVisit(host))
        assertTrue(CloudflareHostState.markShownThisVisit(host))
    }

    @Test
    fun markNeedsCheckBlocksRepeatAndResetClears() {
        val host = "blocked.example"
        CloudflareHostState.resetVisit(host)
        CloudflareHostState.markNeedsCheck(host)
        assertTrue(CloudflareHostState.needsCheck(host))
        // A new source visit clears the needs-check mark.
        CloudflareHostState.resetVisit(host)
        assertFalse(CloudflareHostState.needsCheck(host))
    }
}