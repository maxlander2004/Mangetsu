package eu.kanade.tachiyomi.ui.recents

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecentsDateLabelsTest {

    private val timeZone = TimeZone.getTimeZone("UTC")
    private val locale = Locale.ENGLISH
    private val now = dayAt(2026, Calendar.NOVEMBER, 10, 14, 30)

    private fun dayAt(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long {
        val cal = Calendar.getInstance(timeZone)
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, month)
        cal.set(Calendar.DAY_OF_MONTH, day)
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun today() {
        assertEquals("Today", RecentsDateLabels.relativeLabel(now, now, timeZone, locale))
        assertEquals("Fetched Today", RecentsDateLabels.headerLabel(now, now, timeZone, locale))
    }

    @Test
    fun yesterday() {
        val yesterday = dayAt(2026, Calendar.NOVEMBER, 9, 9, 0)
        assertEquals("Yesterday", RecentsDateLabels.relativeLabel(yesterday, now, timeZone, locale))
        assertEquals("Fetched Yesterday", RecentsDateLabels.headerLabel(yesterday, now, timeZone, locale))
    }

    @Test
    fun twoDaysAgo() {
        val date = dayAt(2026, Calendar.NOVEMBER, 8, 9, 0)
        assertEquals("2 days ago", RecentsDateLabels.relativeLabel(date, now, timeZone, locale))
    }

    @Test
    fun sixDaysAgo() {
        val date = dayAt(2026, Calendar.NOVEMBER, 4, 9, 0)
        assertEquals("6 days ago", RecentsDateLabels.relativeLabel(date, now, timeZone, locale))
    }

    @Test
    fun sevenDaysAgoFormatsDate() {
        val date = dayAt(2026, Calendar.NOVEMBER, 3, 9, 0)
        assertEquals("3 November", RecentsDateLabels.relativeLabel(date, now, timeZone, locale))
    }

    @Test
    fun olderThanMonth() {
        val date = dayAt(2026, Calendar.SEPTEMBER, 1, 9, 0)
        assertEquals("1 September", RecentsDateLabels.relativeLabel(date, now, timeZone, locale))
    }

    @Test
    fun previousYearIncludesYear() {
        val date = dayAt(2025, Calendar.NOVEMBER, 6, 9, 0)
        assertEquals("6 November 2025", RecentsDateLabels.relativeLabel(date, now, timeZone, locale))
    }

    @Test
    fun yearBoundary() {
        val nowYearStart = dayAt(2026, Calendar.JANUARY, 1, 12, 0)
        val yesterday = dayAt(2025, Calendar.DECEMBER, 31, 9, 0)
        assertEquals("Yesterday", RecentsDateLabels.relativeLabel(yesterday, nowYearStart, timeZone, locale))
        val older = dayAt(2025, Calendar.DECEMBER, 20, 9, 0)
        assertEquals("20 December 2025", RecentsDateLabels.relativeLabel(older, nowYearStart, timeZone, locale))
    }

    @Test
    fun daylightSavingChangeDoesNotShowYesterdayForTwoDays() {
        // Europe/Berlin moves the clock forward on 29 March 2026, so that day has 23 hours.
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        val nowAfterChange = dayAt(2026, Calendar.MARCH, 30, 12, 0)
        val twoDaysBefore = dayAt(2026, Calendar.MARCH, 28, 12, 0)
        assertEquals("2 days ago", RecentsDateLabels.relativeLabel(twoDaysBefore, nowAfterChange, berlin, locale))
        val threeDaysBefore = dayAt(2026, Calendar.MARCH, 27, 12, 0)
        assertEquals("3 days ago", RecentsDateLabels.relativeLabel(threeDaysBefore, nowAfterChange, berlin, locale))
    }

    @Test
    fun aliasesWork() {
        assertEquals("Fetched Today", DateHeaderLabels.label(now, now, timeZone, locale))
        assertEquals("Fetched Today", FetchedDateLabels.fetchedLabel(now, now, timeZone, locale))
    }
}