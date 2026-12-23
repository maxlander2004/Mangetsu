package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SourceBrowseCacheTest {
    @Test
    fun `returns value before expiry`() {
        val cache = SourceBrowseCache(1000L)
        cache.put("k", "v", 0L)
        assertEquals("v", cache.get("k", 500L))
    }

    @Test
    fun `expires value after ttl`() {
        val cache = SourceBrowseCache(1000L)
        cache.put("k", "v", 0L)
        assertNull(cache.get("k", 1000L))
    }
}