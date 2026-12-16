package eu.kanade.tachiyomi.util.chapter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterFetchDatesTest {

    private val now = 1_795_400_000_000L

    @Test
    fun usesDateAddedWhenItIsKnown() {
        val added = 1_700_000_000_000L
        assertEquals(added, ChapterFetchDates.initialBase(now, added))
    }

    @Test
    fun fallsBackToNowWithoutDateAdded() {
        assertEquals(now, ChapterFetchDates.initialBase(now, 0L))
        assertEquals(now, ChapterFetchDates.initialBase(now, -1L))
        assertEquals(now, ChapterFetchDates.initialBase(now, now + 86_400_000L))
    }

    @Test
    fun importedChaptersStayOlderThanDateAdded() {
        val added = 1_700_000_000_000L
        val base = ChapterFetchDates.initialBase(now, added)
        val first = ChapterFetchDates.initialFetch(base, 10)
        val last = ChapterFetchDates.initialFetch(base, 1)
        assertTrue(first < added)
        assertTrue(last < added)
        // Values stay unique, so the order is stable.
        assertTrue(first != last)
    }
}
