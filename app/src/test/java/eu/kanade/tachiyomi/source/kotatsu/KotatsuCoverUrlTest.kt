package eu.kanade.tachiyomi.source.kotatsu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KotatsuCoverUrlTest {
    @Test
    fun resolvesRelativeUrl() {
        assertEquals(
            "https://example.com/covers/1.jpg",
            KotatsuCatalogueSource.resolveCoverUrl("https://example.com", "/covers/1.jpg"),
        )
        assertEquals(
            "https://example.com/covers/1.jpg",
            KotatsuCatalogueSource.resolveCoverUrl("https://example.com/", "covers/1.jpg"),
        )
        assertEquals(
            "https://example.com/covers/1.jpg",
            KotatsuCatalogueSource.resolveCoverUrl("https://example.com", "https://example.com/covers/1.jpg"),
        )
    }
}