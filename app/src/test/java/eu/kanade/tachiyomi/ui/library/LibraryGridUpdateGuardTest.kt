package eu.kanade.tachiyomi.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryGridUpdateGuardTest {

    @Test
    fun `safe index returns null outside range`() {
        assertNull(LibraryGridUpdateGuard.safeIndex(-1, 300))
        assertNull(LibraryGridUpdateGuard.safeIndex(300, 300))
        assertEquals(0, LibraryGridUpdateGuard.safeIndex(0, 300))
        assertEquals(299, LibraryGridUpdateGuard.safeIndex(299, 300))
    }

    @Test
    fun `cannot apply while layout is busy`() {
        assertTrue(!LibraryGridUpdateGuard.canApplyNow(true, false, false))
        assertTrue(!LibraryGridUpdateGuard.canApplyNow(false, true, false))
        assertTrue(!LibraryGridUpdateGuard.canApplyNow(false, false, true))
        assertTrue(LibraryGridUpdateGuard.canApplyNow(false, false, false))
    }

    @Test
    fun `snapshot is a defensive copy`() {
        val source = (0 until 300).toList()
        val copy = LibraryGridUpdateGuard.snapshot(source)
        assertEquals(300, copy.size)
        assertTrue(copy !== source)
    }

    @Test
    fun `coalesce keeps only latest snapshot`() {
        val pending = listOf(listOf(1, 2), listOf(3, 4))
        val result = LibraryGridUpdateGuard.coalesce(pending, listOf(5, 6))
        assertEquals(1, result.size)
        assertEquals(listOf(5, 6), result.first())
    }
}