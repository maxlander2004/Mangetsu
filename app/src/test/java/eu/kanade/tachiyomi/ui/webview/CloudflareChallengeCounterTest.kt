package eu.kanade.tachiyomi.ui.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CloudflareChallengeCounterTest {

    @Test
    fun fiftyPollsOnOneChallengeZeroCycles() {
        val c = CloudflareChallengeCounter()
        // One real navigation starts the challenge.
        c.onNavigation("ray1", "https://x/__cf_chl", 1000L)
        assertEquals(1, c.cycles)
        // Fifty polls of the same page must not add a cycle.
        repeat(50) {
            c.poll()
            c.tick()
            c.checkState()
        }
        assertEquals(1, c.cycles)
    }

    @Test
    fun pollsWithNoNavigationAreZeroCycles() {
        val c = CloudflareChallengeCounter()
        repeat(50) { c.poll() }
        assertEquals(0, c.cycles)
    }

    @Test
    fun threeNavigationsThreeCycles() {
        val c = CloudflareChallengeCounter()
        c.onNavigation("ray1", "https://x/1", 1000L)
        c.onNavigation("ray2", "https://x/2", 2000L)
        c.onNavigation("ray3", "https://x/3", 3000L)
        assertEquals(3, c.cycles)
    }

    @Test
    fun samePageNavigationDoesNotDoubleCount() {
        val c = CloudflareChallengeCounter()
        c.onNavigation("ray1", "https://x/1", 1000L)
        c.onNavigation("ray1", "https://x/1", 1500L)
        assertEquals(1, c.cycles)
    }
}
