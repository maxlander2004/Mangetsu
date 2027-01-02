package eu.kanade.tachiyomi.ui.recents

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdatesFeedSevenDaysTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun day(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(utc).apply {
            clear()
            set(year, month, day, 10, 0, 0)
        }.timeInMillis

    @Test
    fun `seven days with four hundred chapters keep every day and every chapter`() {
        val now = day(2026, Calendar.DECEMBER, 28)
        val days = (0..6).map { now - TimeUnit.DAYS.toMillis(it.toLong()) }
        val chapters = days.flatMapIndexed { dayIndex, dayTime ->
            List(60) { chapterIndex ->
                "d${dayIndex}-c$chapterIndex" to dayTime
            }
        }
        val dateByChapter = chapters.toMap()

        val groups = UpdatesFeedDays.group(
            entries = chapters.map { it.first },
            dateOf = { dateByChapter.getValue(it) },
            now = now,
            timeZone = utc,
            locale = Locale.US,
        )

        assertEquals(7, groups.size)
        assertEquals(
            listOf("Today", "Yesterday", "2 days ago", "3 days ago", "4 days ago", "5 days ago", "6 days ago"),
            groups.map { it.label },
        )
        assertEquals(420, groups.sumOf { it.entries.size })
        groups.forEach { assertEquals(60, it.entries.size) }
        assertTrue(groups.flatMap { it.entries }.toSet().size == 420)
    }

    @Test
    fun `initial paging safety cap is twenty`() {
        assertEquals(20, UpdatesPaging.MAX_INITIAL_PAGES)
    }
}
