package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderHudTintTest {

    @Test
    fun `bright pages get a darker more opaque hud glass`() {
        val bright = ReaderHudTintResolver.resolve(0.95f)
        val dark = ReaderHudTintResolver.resolve(0.05f)

        assertTrue(bright.isBrightPage)
        assertFalse(dark.isBrightPage)
        assertNotEquals(bright.fillColor, dark.fillColor)
        // Bright-page glass must be more opaque than dark-page glass.
        assertTrue(alpha(bright.fillColor) > alpha(dark.fillColor))
    }

    @Test
    fun `luminance is clamped and threshold is stable`() {
        assertEquals(true, ReaderHudTintResolver.resolve(2f).isBrightPage)
        assertEquals(false, ReaderHudTintResolver.resolve(-1f).isBrightPage)
        assertTrue(ReaderHudTintResolver.resolve(ReaderHudTintResolver.BRIGHT_LUMINANCE_THRESHOLD).isBrightPage)
        assertFalse(ReaderHudTintResolver.resolve(ReaderHudTintResolver.BRIGHT_LUMINANCE_THRESHOLD - 0.01f).isBrightPage)
    }

    private fun alpha(color: Int): Int = (color ushr 24) and 0xFF
}
