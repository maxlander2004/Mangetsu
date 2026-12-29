package eu.kanade.tachiyomi.ui.recents

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UpdatesFeedDaysLagosTest {

    private val lagos = TimeZone.getTimeZone("Africa/Lagos")

    private fun dayAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(lagos)
        cal.clear()
        cal.set(year, month, day, hour, minute, 0)
        return cal.timeInMillis
    }

    @Test
    fun `six groups at 22 39 Africa Lagos`() {
        val now = dayAt(2026, Calendar.DECEMBER, 29, 22, 39)
        val today = dayAt(2026, Calendar.DECEMBER, 29, 10, 0)
        val yesterday = dayAt(2026, Calendar.DECEMBER, 28, 10, 0)
        val two = dayAt(2026, Calendar.DECEMBER, 27, 10, 0)
        val three = dayAt(2026, Calendar.DECEMBER, 26, 10, 0)
        val four = dayAt(2026, Calendar.DECEMBER, 25, 10, 0)
        val week = dayAt(2026, Calendar.DECEMBER, 22, 10, 0)

        val dates = listOf(today, yesterday, two, three, four, week)
        val entries = dates.flatMapIndexed { i, d -> listOf("e${i}a", "e${i}b").map { it to d } }
        val all = entries.map { it.first }

        val dateByEntry = entries.associate { it.first to it.second }

        val groups = UpdatesFeedDays.group(
            entries = all,
            dateOf = { dateByEntry.getValue(it) },
            now = now,
            timeZone = lagos,
            locale = Locale.ENGLISH,
        )

        assertEquals(6, groups.size)
        assertEquals(
            listOf("Today", "Yesterday", "2 days ago", "3 days ago", "4 days ago", "22 December"),
            groups.map { it.label },
        )
        assertEquals(all.toSet(), groups.flatMap { it.entries }.toSet())
        groups.forEach { assertEquals(2, it.entries.size) }
    }

    @Test
    fun `yesterday stays yesterday just after midnight`() {
        val now = dayAt(2026, Calendar.DECEMBER, 30, 0, 30)
        val yesterday = dayAt(2026, Calendar.DECEMBER, 29, 10, 0)
        val groups = UpdatesFeedDays.group(
            entries = listOf("x"),
            dateOf = { yesterday },
            now = now,
            timeZone = lagos,
            locale = Locale.ENGLISH,
        )
        assertEquals("Yesterday", groups.single().label)
    }
}
