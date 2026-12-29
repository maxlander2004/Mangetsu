package eu.kanade.tachiyomi.ui.recents

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UpdatesFeedDaysTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun time(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance(utc).apply {
            clear()
            set(year, month, day, hour, 0, 0)
        }.timeInMillis

    private fun startOfDay(time: Long): Long = RecentsDateLabels.startOfDay(time, utc)

    @Test
    fun `every past day is one group in newest first order`() {
        val now = time(2026, Calendar.DECEMBER, 28)
        val today = now
        val yesterday = now - TimeUnit.DAYS.toMillis(1)
        val threeDaysAgo = now - TimeUnit.DAYS.toMillis(3)
        val weeksAgo = now - TimeUnit.DAYS.toMillis(40)

        // Simulate four loaded pages, from newest to oldest. A page can hold many days.
        val pages = listOf(
            listOf("today-a", "today-b", "yesterday-a"),
            listOf("yesterday-b", "three-a", "three-b"),
            listOf("three-c", "three-d", "weeks-a"),
            listOf("weeks-b"),
        )
        val dateByEntry = mapOf(
            "today-a" to today,
            "today-b" to today + TimeUnit.MINUTES.toMillis(1),
            "yesterday-a" to yesterday,
            "yesterday-b" to yesterday + TimeUnit.MINUTES.toMillis(1),
            "three-a" to threeDaysAgo,
            "three-b" to threeDaysAgo + TimeUnit.MINUTES.toMillis(1),
            "three-c" to threeDaysAgo + TimeUnit.MINUTES.toMillis(2),
            "three-d" to threeDaysAgo + TimeUnit.MINUTES.toMillis(3),
            "weeks-a" to weeksAgo,
            "weeks-b" to weeksAgo + TimeUnit.MINUTES.toMillis(1),
        )
        val allRows = pages.flatten()

        val groups = UpdatesFeedDays.group(
            entries = allRows,
            dateOf = { dateByEntry.getValue(it) },
            now = now,
            timeZone = utc,
            locale = Locale.US,
        )

        assertEquals(4, groups.size)
        assertEquals(listOf("Today", "Yesterday", "3 days ago", "18 November"), groups.map { it.label })
        assertEquals(
            listOf(startOfDay(today), startOfDay(yesterday), startOfDay(threeDaysAgo), startOfDay(weeksAgo)),
            groups.map { it.startOfDay },
        )
        assertEquals(listOf("today-a", "today-b"), groups[0].entries)
        assertEquals(listOf("yesterday-a", "yesterday-b"), groups[1].entries)
        assertEquals(listOf("three-a", "three-b", "three-c", "three-d"), groups[2].entries)
        assertEquals(listOf("weeks-a", "weeks-b"), groups[3].entries)
        assertEquals(allRows.toSet(), groups.flatMap { it.entries }.toSet())
    }

    @Test
    fun `a day with many entries keeps all of them`() {
        val now = time(2026, Calendar.DECEMBER, 28)
        val entries = List(120) { now - TimeUnit.MINUTES.toMillis(it.toLong()) }

        val groups = UpdatesFeedDays.group(
            entries = entries,
            dateOf = { it },
            now = now,
            timeZone = utc,
            locale = Locale.US,
        )

        assertEquals(1, groups.size)
        assertEquals(120, groups.first().entries.size)
    }

    @Test
    fun `older years show the exact date with the year`() {
        val now = time(2026, Calendar.DECEMBER, 28)
        val old = time(2025, Calendar.NOVEMBER, 6)

        val label = UpdatesFeedDays.group(
            entries = listOf(old),
            dateOf = { it },
            now = now,
            timeZone = utc,
            locale = Locale.US,
        ).single().label

        assertEquals("6 November 2025", label)
    }
}
