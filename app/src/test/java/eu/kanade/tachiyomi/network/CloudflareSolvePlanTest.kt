package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareSolvePlanTest {

    @Test
    fun `foreground page request solves silently first`() {
        // The first step is the hidden attempt: no dialog, no activity, no toast.
        assertEquals(
            CloudflareSolveStep.HIDDEN,
            CloudflareSolvePlan.firstStep(
                foreground = true,
                isImage = false,
                autoSolveDisabled = false,
                hasUi = true,
            ),
        )
    }

    @Test
    fun `interactive or timed out page opens the manual dialog`() {
        assertEquals(
            CloudflareSolveStep.MANUAL_DIALOG,
            CloudflareSolvePlan.afterHiddenFailure(
                foreground = true,
                isImage = false,
                hasUi = true,
                blocked = false,
            ),
        )
    }

    @Test
    fun `background request posts only a notification`() {
        assertEquals(
            CloudflareSolveStep.BACKGROUND_NOTIFICATION,
            CloudflareSolvePlan.afterHiddenFailure(
                foreground = false,
                isImage = false,
                hasUi = true,
                blocked = false,
            ),
        )
        // Background is hidden first even when automatic solving is enabled.
        assertEquals(
            CloudflareSolveStep.HIDDEN,
            CloudflareSolvePlan.firstStep(false, false, false, true),
        )
    }

    @Test
    fun `image request never opens the dialog`() {
        assertEquals(
            CloudflareSolveStep.FAIL,
            CloudflareSolvePlan.afterHiddenFailure(
                foreground = true,
                isImage = true,
                hasUi = true,
                blocked = false,
            ),
        )
    }

    @Test
    fun `library refresh never opens the dialog over the screen`() {
        // The app is in the foreground on Recents, but the check belongs to a library refresh.
        assertEquals(
            CloudflareSolveStep.BACKGROUND_NOTIFICATION,
            CloudflareSolvePlan.afterHiddenFailure(
                foreground = true,
                isImage = false,
                hasUi = true,
                blocked = false,
                backgroundJob = true,
            ),
        )
        assertEquals(
            CloudflareSolveStep.BACKGROUND_NOTIFICATION,
            CloudflareSolvePlan.firstStep(
                foreground = true,
                isImage = false,
                autoSolveDisabled = true,
                hasUi = true,
                backgroundJob = true,
            ),
        )
    }

    @Test
    fun `background host mode is per host`() {
        CloudflareBackgroundRequests.begin("a.example")
        try {
            assertTrue(CloudflareBackgroundRequests.isActive("a.example"))
            assertFalse(CloudflareBackgroundRequests.isActive("b.example"))
        } finally {
            CloudflareBackgroundRequests.end("a.example")
        }
        assertFalse(CloudflareBackgroundRequests.isActive("a.example"))
    }

    @Test
    fun `blocked page never opens the dialog`() {
        assertEquals(
            CloudflareSolveStep.FAIL,
            CloudflareSolvePlan.afterHiddenFailure(
                foreground = true,
                isImage = false,
                hasUi = true,
                blocked = true,
            ),
        )
    }

    @Test
    fun `disable automatic solving changes the order`() {
        // Foreground page goes straight to the manual dialog, the hidden attempt is skipped.
        assertEquals(
            CloudflareSolveStep.MANUAL_DIALOG,
            CloudflareSolvePlan.firstStep(true, false, autoSolveDisabled = true, hasUi = true),
        )
        // Background still never opens UI.
        assertEquals(
            CloudflareSolveStep.BACKGROUND_NOTIFICATION,
            CloudflareSolvePlan.firstStep(false, false, autoSolveDisabled = true, hasUi = true),
        )
        // No UI solver at all: nothing to do.
        assertEquals(
            CloudflareSolveStep.FAIL,
            CloudflareSolvePlan.firstStep(true, false, autoSolveDisabled = true, hasUi = false),
        )
    }

    @Test
    fun `browser like user agent removes only the webview markers`() {
        val webViewUa = "Mozilla/5.0 (Linux; Android 13; TECNO CI6 Build/TP1A.220624.014; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.58 Mobile Safari/537.36"
        val expected = "Mozilla/5.0 (Linux; Android 13; TECNO CI6 Build/TP1A.220624.014) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.8154.58 Mobile Safari/537.36"
        assertEquals(expected, browserLikeUserAgent(webViewUa))
        assertTrue(isBrowserLikeUserAgent(browserLikeUserAgent(webViewUa)))
        assertFalse(isBrowserLikeUserAgent(webViewUa))
    }

    @Test
    fun `browser like user agent keeps a plain user agent unchanged`() {
        val plain = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"
        assertEquals(plain, browserLikeUserAgent(plain))
    }

    @Test
    fun `browser like user agent handles blank input`() {
        assertNull(browserLikeUserAgent(null))
        assertNull(browserLikeUserAgent("   "))
    }
}
