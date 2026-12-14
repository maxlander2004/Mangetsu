package eu.kanade.tachiyomi.data.backup.restore.kotatsu

/**
 * Kotatsu stores epoch milliseconds. Older or hand-made backups can hold seconds,
 * so every value goes through [toEpochMillis] before it reaches the database.
 */
object KotatsuTimestamps {

    /** Anything below this is a seconds value, not a milliseconds value (~1973). */
    private const val MILLIS_THRESHOLD = 100_000_000_000L

    fun toEpochMillis(value: Long): Long = when {
        value <= 0L -> 0L
        value < MILLIS_THRESHOLD -> value * 1000L
        else -> value
    }
}
