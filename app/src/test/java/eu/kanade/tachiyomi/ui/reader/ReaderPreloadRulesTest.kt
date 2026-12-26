package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderPreloadRulesTest {

    @Test
    fun `preloads whole chapter on unmetered network`() {
        assertTrue(ReaderPreloadRules.shouldPreloadWholeChapter(isMetered = false, dataSaver = false))
    }

    @Test
    fun `does not preload whole chapter on metered network`() {
        assertFalse(ReaderPreloadRules.shouldPreloadWholeChapter(isMetered = true, dataSaver = false))
    }

    @Test
    fun `data saver disables whole chapter preload`() {
        assertFalse(ReaderPreloadRules.shouldPreloadWholeChapter(isMetered = false, dataSaver = true))
    }

    @Test
    fun `mobile look ahead is small`() {
        assertEquals(3, ReaderPreloadRules.lookAheadCount(dataSaver = false))
        assertEquals(1, ReaderPreloadRules.lookAheadCount(dataSaver = true))
    }

    @Test
    fun `mobile queue contains only a small look ahead`() {
        assertEquals(listOf(4, 5, 6, 7), ReaderPreloadRules.mobileQueueIndexes(4, 10, 3))
        assertEquals(listOf(8, 9), ReaderPreloadRules.mobileQueueIndexes(8, 10, 3))
    }
}