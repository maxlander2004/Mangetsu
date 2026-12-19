package eu.kanade.tachiyomi.source.kotatsu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotatsuInfiniteScrollTest {

    @Test
    fun hasNextWhenRawItemsAndNotAllDup() {
        assertTrue(KotatsuCatalogueSource.Companion.hasNextForTest(20, false))
    }

    @Test
    fun noHasNextWhenEmpty() {
        assertFalse(KotatsuCatalogueSource.Companion.hasNextForTest(0, false))
    }

    @Test
    fun noHasNextWhenAllDup() {
        assertFalse(KotatsuCatalogueSource.Companion.hasNextForTest(20, true))
    }

    @Test
    fun nextOffsetAddsRawCount() {
        assertEquals(40, KotatsuCatalogueSource.Companion.nextOffsetForTest(20, 20))
        assertEquals(20, KotatsuCatalogueSource.Companion.nextOffsetForTest(0, 20))
    }
}
