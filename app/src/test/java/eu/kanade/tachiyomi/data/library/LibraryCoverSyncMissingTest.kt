package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LibraryCoverSyncMissingTest {
    @Test
    fun resolvesRelativeCoverUrl() {
        assertEquals(
            "https://example.com/covers/1.jpg",
            KotatsuCatalogueSource.resolveCoverUrl("https://example.com", "/covers/1.jpg"),
        )
    }
}