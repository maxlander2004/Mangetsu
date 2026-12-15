package eu.kanade.tachiyomi.data.database.models

import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PrepareCoverUpdateTest {
    @Test
    fun resolvesAbsoluteCoverUrlUnchanged() {
        assertEquals(
            "https://example.com/covers/1.jpg",
            KotatsuCatalogueSource.resolveCoverUrl("https://example.com", "https://example.com/covers/1.jpg"),
        )
    }
}