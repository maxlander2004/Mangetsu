package eu.kanade.tachiyomi.util.chapter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChapterReplacementDatesTest {

    @Test
    fun preservesByNumber() {
        val old = ChapterReplacementDates.DeletedChapter(5f, "old-url", "Chapter 5", 12345L)
        val preserved = ChapterReplacementDates.preservedDateFetch(5f, "new-url", "Chapter 5", listOf(old))
        assertEquals(12345L, preserved)
    }

    @Test
    fun preservesByUrl() {
        val old = ChapterReplacementDates.DeletedChapter(0f, "same-url", "Chapter", 999L)
        val preserved = ChapterReplacementDates.preservedDateFetch(7f, "same-url", "Chapter 7", listOf(old))
        assertEquals(999L, preserved)
    }

    @Test
    fun noMatchReturnsNull() {
        val old = ChapterReplacementDates.DeletedChapter(5f, "old-url", "Chapter 5", 12345L)
        val preserved = ChapterReplacementDates.preservedDateFetch(6f, "new-url", "Chapter 6", listOf(old))
        assertNull(preserved)
    }

    @Test
    fun ignoresZeroDateFetch() {
        val old = ChapterReplacementDates.DeletedChapter(5f, "old-url", "Chapter 5", 0L)
        val preserved = ChapterReplacementDates.preservedDateFetch(5f, "new-url", "Chapter 5", listOf(old))
        assertNull(preserved)
    }

    @Test
    fun picksOldestDateWhenMultiple() {
        val old1 = ChapterReplacementDates.DeletedChapter(5f, "u1", "Chapter 5", 200L)
        val old2 = ChapterReplacementDates.DeletedChapter(5f, "u2", "Chapter 5", 100L)
        val preserved = ChapterReplacementDates.preservedDateFetch(5f, "new", "Chapter 5", listOf(old1, old2))
        assertEquals(100L, preserved)
    }
}