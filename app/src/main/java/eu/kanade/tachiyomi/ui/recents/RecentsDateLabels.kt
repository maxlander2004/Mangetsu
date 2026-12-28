package eu.kanade.tachiyomi.ui.recents

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Builds the header text for one day in the Updates list from a real fetch date.
 *
 * The phone's local time zone is used so that "Today" and "Yesterday" follow
 * the calendar day the user is in.
 */
object RecentsDateLabels {

    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun startOfDay(timeMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val calendar = Calendar.getInstance(timeZone)
        calendar.timeInMillis = timeMillis
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    /**
     * Relative part of the header: "Today", "Yesterday", "2 days ago", or a
     * formatted date such as "6 November" / "6 November 2025".
     */
    fun relativeLabel(
        dateMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        // Count calendar days, not 24-hour blocks. A daylight saving change makes a day 23 or
        // 25 hours long, and a millisecond division would then label two days as "Yesterday".
        val dayDiff = calendarDayDiff(dateMillis, nowMillis, timeZone)
        return when {
            dayDiff <= 0 -> "Today"
            dayDiff == 1 -> "Yesterday"
            dayDiff in 2..6 -> "$dayDiff days ago"
            else -> formatDate(dateMillis, nowMillis, timeZone, locale)
        }
    }

    /**
     * Full header text, including the "Fetched" prefix used by Updates.
     */
    fun headerLabel(
        dateMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = "Fetched " + relativeLabel(dateMillis, nowMillis, timeZone, locale)

    fun label(
        dateMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = headerLabel(dateMillis, nowMillis, timeZone, locale)

    fun fetchedLabel(
        dateMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = headerLabel(dateMillis, nowMillis, timeZone, locale)

    /** Number of calendar days from [fromMillis] to [toMillis], in [timeZone]. */
    private fun calendarDayDiff(fromMillis: Long, toMillis: Long, timeZone: TimeZone): Int {
        val zone = timeZone.toZoneId()
        val from = Instant.ofEpochMilli(fromMillis).atZone(zone).toLocalDate()
        val to = Instant.ofEpochMilli(toMillis).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(from, to).toInt()
    }

    private fun formatDate(
        dateMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone,
        locale: Locale,
    ): String {
        val nowCalendar = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val dateCalendar = Calendar.getInstance(timeZone).apply { timeInMillis = dateMillis }
        val sameYear = nowCalendar.get(Calendar.YEAR) == dateCalendar.get(Calendar.YEAR)
        val pattern = if (sameYear) "d MMMM" else "d MMMM yyyy"
        val formatter = SimpleDateFormat(pattern, locale)
        formatter.timeZone = timeZone
        return formatter.format(java.util.Date(dateMillis))
    }
}

val DateItemLabels = RecentsDateLabels
val DateHeaderLabels = RecentsDateLabels
val FetchedDateLabels = RecentsDateLabels