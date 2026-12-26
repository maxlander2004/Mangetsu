package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderSourceInitRulesTest {

    @Test
    fun `reader init waits when the source list is late`() {
        assertTrue(ReaderSourceInitRules.needsSourceWait(0))
        assertFalse(ReaderSourceInitRules.needsSourceWait(3))
    }

    @Test
    fun `reader init can use a registered source`() {
        assertTrue(ReaderSourceInitRules.canUseSource(42L, setOf(42L)))
        assertFalse(ReaderSourceInitRules.canUseSource(42L, setOf(7L)))
    }
}
