package eu.kanade.tachiyomi.util.chapter

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterImportPolicyTest {

    private val now = 1_795_400_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun explicitInitialImportCounts() {
        assertTrue(ChapterImportPolicy.isInitialImport(true, false, false, 0L, now))
    }

    @Test
    fun pendingAnchorCounts() {
        assertTrue(ChapterImportPolicy.isInitialImport(false, false, true, 0L, now))
    }

    @Test
    fun emptyDbRecentTitleCounts() {
        assertTrue(ChapterImportPolicy.isInitialImport(false, true, false, now - 5 * day, now))
    }

    @Test
    fun emptyDbOldTitleDoesNotCount() {
        assertFalse(ChapterImportPolicy.isInitialImport(false, true, false, now - 60 * day, now))
    }

    @Test
    fun emptyDbUnknownDateDoesNotCount() {
        assertFalse(ChapterImportPolicy.isInitialImport(false, true, false, 0L, now))
    }

    @Test
    fun nonEmptyDbNeverCountsAsImport() {
        assertFalse(ChapterImportPolicy.isInitialImport(false, false, false, now - 1 * day, now))
    }
}