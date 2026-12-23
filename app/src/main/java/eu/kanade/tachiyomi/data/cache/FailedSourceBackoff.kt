package eu.kanade.tachiyomi.data.cache

class FailedSourceBackoff(
    private val baseMs: Long = 60_000L,
    private val maxMs: Long = 24 * 60 * 60 * 1000L,
) {
    fun nextDelayMs(failureCount: Int): Long {
        if (failureCount <= 0) return 0L
        var delay = baseMs
        repeat(failureCount - 1) { delay = (delay * 2).coerceAtMost(maxMs) }
        return delay.coerceAtMost(maxMs)
    }

    fun shouldSkip(lastFailureAt: Long, failureCount: Int, now: Long = System.currentTimeMillis()): Boolean {
        if (failureCount <= 0) return false
        return now - lastFailureAt < nextDelayMs(failureCount)
    }
}