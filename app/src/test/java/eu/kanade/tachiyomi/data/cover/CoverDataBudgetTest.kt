package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverDataBudgetTest {
    @Test
    fun exceededAfterLimit() {
        val b = CoverDataBudget(100)
        b.add(60)
        assertFalse(b.exceeded)
        b.add(50)
        assertTrue(b.exceeded)
    }
    @Test
    fun canDownloadRespectsBudget() {
        val b = CoverDataBudget(100)
        b.add(90)
        assertFalse(b.canDownload(20))
        assertTrue(b.canDownload(5))
    }
    @Test
    fun resetClears() {
        val b = CoverDataBudget(100)
        b.add(100)
        b.reset()
        assertEquals(0L, b.usedBytes)
    }
    @Test
    fun unlimited() {
        val b = CoverDataBudget(-1)
        assertTrue(b.unlimited)
        assertTrue(b.canDownload(1_000_000))
    }
}