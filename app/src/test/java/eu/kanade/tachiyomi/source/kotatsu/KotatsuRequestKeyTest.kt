package eu.kanade.tachiyomi.source.kotatsu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KotatsuRequestKeyTest {

    @Test
    fun buildsStableKey() {
        assertEquals(
            "popular||",
            KotatsuCatalogueSource.Companion.requestKeyForTest("popular", "", null),
        )
    }

    @Test
    fun includesQueryAndFilters() {
        assertEquals(
            "search|naruto|FilterList(size=0)",
            KotatsuCatalogueSource.Companion.requestKeyForTest("search", "naruto", "FilterList(size=0)"),
        )
    }
}
