package eu.kanade.tachiyomi.data.cover

/**
 * Tracks bytes used by a cover search run on a metered network and enforces a budget.
 */
class CoverDataBudget(
    val limitBytes: Long = DEFAULT_LIMIT_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var usedBytes: Long = 0
        private set

    val remainingBytes: Long get() = (limitBytes - usedBytes).coerceAtLeast(0L)
    val exceeded: Boolean get() = limitBytes >= 0 && usedBytes >= limitBytes
    val unlimited: Boolean get() = limitBytes < 0

    fun add(bytes: Long): Long {
        if (bytes <= 0) return usedBytes
        usedBytes += bytes
        return usedBytes
    }

    fun canDownload(estSizeBytes: Long = 0L): Boolean {
        if (unlimited) return true
        if (exceeded) return false
        return usedBytes + estSizeBytes <= limitBytes
    }

    fun reset() { usedBytes = 0L }

    companion object {
        const val DEFAULT_LIMIT_BYTES = 40L * 1024L * 1024L
        val PRESET_LIMITS = listOf(20L, 40L, 100L).map { it * 1024L * 1024L }
    }
}