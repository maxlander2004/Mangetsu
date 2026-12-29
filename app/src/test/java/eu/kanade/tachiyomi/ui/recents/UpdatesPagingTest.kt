package eu.kanade.tachiyomi.ui.recents

import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdatesPagingTest {

    private val now = System.currentTimeMillis()
    private val limit = UpdatesPaging.PAGE_LIMIT

    private fun yesterday() = UpdatesPaging.startOfDay(now) - TimeUnit.HOURS.toMillis(4)

    @Test
    fun `first load covers today and yesterday`() {
        // A full page of today only is not enough: an older page must follow.
        val todayOnly = List(limit) { now }
        assertTrue(
            UpdatesPaging.shouldLoadMoreInitialPages(
                pagesFetched = 1,
                pageSize = todayOnly.size,
                pageLimit = limit,
                fetchTimes = todayOnly,
                now = now,
            ),
        )

        // The second page brings yesterday in, so the load stops there.
        val todayAndYesterday = todayOnly + List(10) { yesterday() }
        assertFalse(
            UpdatesPaging.shouldLoadMoreInitialPages(
                pagesFetched = 2,
                pageSize = 10,
                pageLimit = limit,
                fetchTimes = todayAndYesterday,
                now = now,
            ),
        )
        assertTrue(UpdatesPaging.coversTodayAndYesterday(todayAndYesterday, now))
        assertFalse(UpdatesPaging.coversTodayAndYesterday(todayOnly, now))
    }

    @Test
    fun `first load stops when the database has no older rows`() {
        val shortPage = List(12) { now }
        assertFalse(
            UpdatesPaging.shouldLoadMoreInitialPages(
                pagesFetched = 1,
                pageSize = shortPage.size,
                pageLimit = limit,
                fetchTimes = shortPage,
                now = now,
            ),
        )
    }

    @Test
    fun `second page is added without dropping earlier items`() {
        val firstPage = List(limit) { "today-$it" }
        var loaded = UpdatesPaging.appendPage(emptyList(), firstPage)

        loaded = UpdatesPaging.appendPage(loaded, List(10) { "yesterday-$it" })

        assertEquals(limit + 10, loaded.size)
        assertEquals(firstPage, loaded.take(limit))
        assertEquals("yesterday-0", loaded[limit])
        assertEquals("yesterday-9", loaded.last())
    }

    @Test
    fun `four pages keep every older day and every entry`() {
        // Page 1 and 2 are today, page 3 starts yesterday, page 4 is three days old.
        val pages = listOf(
            List(limit) { "today-$it" },
            List(limit) { "today-more-$it" },
            List(limit) { "yesterday-$it" },
            List(12) { "three-days-$it" },
        )
        var loaded = emptyList<String>()
        pages.forEach { page -> loaded = UpdatesPaging.appendPage(loaded, page) }

        assertEquals(pages.sumOf { it.size }, loaded.size)
        assertEquals("today-0", loaded.first())
        assertEquals("three-days-11", loaded.last())
        assertEquals(pages[2].toSet(), loaded.drop(limit * 2).take(limit).toSet())
        assertEquals(pages[3], loaded.takeLast(12))
    }

    @Test
    fun `paging requests the next older page only after a scroll`() {
        // The first page is shown and the user has not scrolled yet.
        assertFalse(UpdatesPaging.shouldRequestNextPage(finished = false, userScrolledDownAgain = false))
        // The user scrolls down: the next page must load, and all shown items stay.
        assertTrue(UpdatesPaging.shouldRequestNextPage(finished = false, userScrolledDownAgain = true))
        // The database is empty: no page request.
        assertFalse(UpdatesPaging.shouldRequestNextPage(finished = true, userScrolledDownAgain = true))
    }

    @Test
    fun `scrolling back does not refetch`() {
        // A page that just arrived must not start the next one by itself.
        assertEquals(
            false,
            UpdatesPaging.shouldRequestNextPage(finished = false, userScrolledDownAgain = false),
        )
        // Only an active scroll down at the end of the list loads older days.
        assertTrue(
            UpdatesPaging.shouldRequestNextPage(finished = false, userScrolledDownAgain = true),
        )
        // Nothing more to read.
        assertFalse(
            UpdatesPaging.shouldRequestNextPage(finished = true, userScrolledDownAgain = true),
        )
    }
}
