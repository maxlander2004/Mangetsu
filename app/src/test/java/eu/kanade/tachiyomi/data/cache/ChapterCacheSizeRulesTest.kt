package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChapterCacheSizeRulesTest {

    @Test
    fun `cache size is two percent of free space`() {
        val free = 1_000_000_000L
        assertEquals(20_000_000L, ChapterCacheSizeRules.cacheSizeBytes(free))
    }

    @Test
    fun `cache size has a ten mb minimum`() {
        assertEquals(10L * 1024 * 1024, ChapterCacheSizeRules.cacheSizeBytes(100L))
    }

    @Test
    fun `cache size has a 250 mb maximum`() {
        assertEquals(250L * 1024 * 1024, ChapterCacheSizeRules.cacheSizeBytes(100L * 1024 * 1024 * 1024))
    }
}