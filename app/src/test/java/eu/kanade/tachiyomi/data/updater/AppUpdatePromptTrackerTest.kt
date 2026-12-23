package eu.kanade.tachiyomi.data.updater

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppUpdatePromptTrackerTest {
    @Test
    fun `prompts for a new version`() {
        assertTrue(AppUpdatePromptTracker.shouldPrompt("", "v1.12.47"))
        assertTrue(AppUpdatePromptTracker.shouldPrompt("v1.12.46", "v1.12.47"))
    }

    @Test
    fun `does not prompt for the same version twice`() {
        assertFalse(AppUpdatePromptTracker.shouldPrompt("v1.12.47", "v1.12.47"))
    }
}