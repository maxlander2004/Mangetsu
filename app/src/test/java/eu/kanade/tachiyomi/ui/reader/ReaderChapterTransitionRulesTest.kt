package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderChapterTransitionRulesTest {

    @Test
    fun `scroll past the last page moves into the next chapter`() {
        assertTrue(ReaderChapterTransitionRules.reachedLastPage(4, 5))
        assertFalse(ReaderChapterTransitionRules.reachedLastPage(3, 5))
    }

    @Test
    fun `finds a chapter by id in the chapter list`() {
        assertEquals(1, ReaderChapterTransitionRules.indexOfChapter(listOf(1L, 2L, 3L), 2L))
        assertEquals(-1, ReaderChapterTransitionRules.indexOfChapter(listOf(1L, 2L, 3L), 9L))
    }
}
