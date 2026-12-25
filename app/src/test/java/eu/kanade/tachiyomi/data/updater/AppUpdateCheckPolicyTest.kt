package eu.kanade.tachiyomi.data.updater

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppUpdateCheckPolicyTest {

    @Test
    fun `checks on first foreground open when online`() {
        assertTrue(AppUpdateCheckPolicy.shouldCheck(true, true, 0L, 1000L))
    }

    @Test
    fun `does not check in background`() {
        assertFalse(AppUpdateCheckPolicy.shouldCheck(false, true, 0L, 1000L))
    }

    @Test
    fun `does not check while offline`() {
        assertFalse(AppUpdateCheckPolicy.shouldCheck(true, false, 0L, 1000L))
    }

    @Test
    fun `does not check more often than every three minutes`() {
        val now = 100_000L
        val recent = 90_000L
        assertFalse(AppUpdateCheckPolicy.shouldCheck(true, true, recent, now))
    }

    @Test
    fun `checks again after three minutes`() {
        val now = 10_000L + AppUpdateCheckPolicy.CHECK_INTERVAL_MS
        val old = 10_000L
        assertTrue(AppUpdateCheckPolicy.shouldCheck(true, true, old, now))
    }

    @Test
    fun `a 304 means no notice`() {
        assertTrue(AppUpdateCheckPolicy.isNotModified(304))
        assertFalse(AppUpdateCheckPolicy.isNotModified(200))
    }

    @Test
    fun `notifies once per version`() {
        assertTrue(AppUpdateCheckPolicy.shouldNotify("v2", "", "", false))
        assertFalse(AppUpdateCheckPolicy.shouldNotify("v2", "v2", "", false))
        assertFalse(AppUpdateCheckPolicy.shouldNotify("v2", "", "v2", false))
    }

    @Test
    fun `never notifies in the reader`() {
        assertFalse(AppUpdateCheckPolicy.shouldNotify("v2", "", "", true))
    }
}
