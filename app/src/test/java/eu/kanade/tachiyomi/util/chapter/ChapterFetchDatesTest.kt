package eu.kanade.tachiyomi.util.chapter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterFetchDatesTest {

    private val now = 1_795_400_000_000L
    private val day = ChapterFetchDates.DAY_MS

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
        assertTrue(first != last)
    }

    @Test
    fun firstImportUsesReleaseDateWithinWindow() {
        val added = now - 10 * day
        val upload = now - 2 * day
        val fetch = ChapterFetchDates.initialFetch(now, added, upload, 5)
        assertEquals(ChapterFetchDates.clamp(upload, added + 1, now) + 5, fetch)
        assertTrue(fetch > added)
    }

    @Test
    fun olderReleaseStaysHidden() {
        val added = now - 10 * day
        val upload = now - 60 * day
        val fetch = ChapterFetchDates.initialFetch(now, added, upload, 5)
        assertTrue(fetch < added)
    }

    @Test
    fun noUploadDateFallsBackToNow() {
        val added = now - 10 * day
        val fetch = ChapterFetchDates.initialFetch(now, added, 0L, 5)
        assertEquals(now - 5, fetch)
    }

    @Test
    fun chaptersOnSameDayKeepOrder() {
        val added = now - 10 * day
        val upload = now - 2 * day
        val first = ChapterFetchDates.initialFetch(now, added, upload, 10)
        val second = ChapterFetchDates.initialFetch(now, added, upload, 9)
        assertTrue(first > second)
    }

    @Test
    fun newChapterUsesReleaseDateWhenRecent() {
        val upload = now - 1 * day
        assertEquals(upload + 3, ChapterFetchDates.newFetch(now, 3, upload))
    }

    @Test
    fun newChapterUsesFetchDateWhenOldUpload() {
        val upload = now - 10 * day
        assertEquals(now + 3, ChapterFetchDates.newFetch(now, 3, upload))
    }

    @Test
    fun midnightUsesLocalDay() {
        val ts = now
        val m = ChapterFetchDates.midnight(ts)
        assertTrue(m <= ts)
        assertTrue(ts - m < ChapterFetchDates.DAY_MS)
    }
}
