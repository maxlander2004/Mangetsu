package eu.kanade.tachiyomi.ui.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CloudflareChallengeCounterTest {

    @Test
    fun fiftyPollsSameChallengeZeroCycles() {
        val c = CloudflareChallengeCounter()
        // First navigation starts cycle 1.
        c.onNewChallenge("ray1", "https://x/__cf_chl", 1000L)
        // 50 polls do NOT call onNewChallenge; cycles stays 1? Actually spec: 50 polls = 0 additional cycles.
        // Re-calling with same key counts 0 more.
        repeat(50) { c.onNewChallenge("ray1", "https://x/__cf_chl", 1000L + it) }
        assertEquals(1, c.cycles) // only the initial navigation counted
    }

    @Test
    fun threeNavigationsThreeCycles() {
        val c = CloudflareChallengeCounter()
        c.onNewChallenge("ray1", "https://x/1", 1000L)
        c.onNewChallenge("ray2", "https://x/2", 2000L)
        c.onNewChallenge("ray3", "https://x/3", 3000L)
        assertEquals(3, c.cycles)
    }
}