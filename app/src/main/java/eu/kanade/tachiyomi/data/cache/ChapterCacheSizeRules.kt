package eu.kanade.tachiyomi.data.cache

/**
 * Small rules for the page cache size, following Kotatsu's auto sizing.
 */
object ChapterCacheSizeRules {

    const val MIN_BYTES: Long = 10L * 1024 * 1024
    const val MAX_BYTES: Long = 250L * 1024 * 1024
    const val DISK_PERCENTAGE: Double = 0.02

    /**
     * Cache size for [freeSpaceBytes] of available space: 2% of free space,
     * clamped to 10 MB .. 250 MB.
     */
    fun cacheSizeBytes(freeSpaceBytes: Long): Long =
        (freeSpaceBytes * DISK_PERCENTAGE).toLong().coerceIn(MIN_BYTES, MAX_BYTES)

    /**
     * Keeps the existing preloadSize setting useful by scaling the auto size.
     */
    fun scaledCacheSizeBytes(freeSpaceBytes: Long, preloadSize: Int): Long =
        (cacheSizeBytes(freeSpaceBytes) * preloadSize / 6).coerceIn(MIN_BYTES, MAX_BYTES)
}

val CacheSizeRules = ChapterCacheSizeRules