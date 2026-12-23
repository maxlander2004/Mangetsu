package eu.kanade.tachiyomi.ui.recents

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecentsRefreshPolicyTest {

    @Test
    fun `initial load moves to top but cached refresh keeps scroll position`() {
        assertTrue(RecentsPresenter.moveToTopOnRefresh(true))
        assertFalse(RecentsPresenter.moveToTopOnRefresh(false))
    }
}
