package eu.kanade.tachiyomi.ui.recents

import java.util.Locale
import java.util.TimeZone

/** One real calendar day in the Updates feed, with all of its entries. */
data class UpdatesDayGroup<T>(
    val startOfDay: Long,
    val label: String,
    val entries: List<T>,
)

/**
 * Groups Updates rows by the real day of their fetch time.
 *
 * It keeps every row, orders the days newest first, and gives each day the same
 * label rule as the header: Today, Yesterday, "x days ago", then the exact date.
 * A page can hold rows of many days; no day is dropped.
 */
object UpdatesFeedDays {

    fun <T> group(
        entries: List<T>,
        dateOf: (T) -> Long,
        now: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<UpdatesDayGroup<T>> {
        return entries
            .groupBy { RecentsDateLabels.startOfDay(dateOf(it), timeZone) }
            .toSortedMap(compareByDescending { it })
            .map { (startOfDay, dayEntries) ->
                UpdatesDayGroup(
                    startOfDay = startOfDay,
                    label = RecentsDateLabels.relativeLabel(
                        startOfDay,
                        now,
                        timeZone,
                        locale,
                    ),
                    entries = dayEntries,
                )
            }
    }
}
