package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.database.models.Category
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ResolveActiveCategoryIndexTest {

    private fun cat(order: Int, id: Int = order): Category =
        Category.create("c$order").apply { this.order = order; this.id = id }

    @Test
    fun emptyListReturnsNull() {
        assertNull(resolveActiveCategoryIndex(emptyList(), true, 0, 0))
    }

    @Test
    fun oneCategoryStaleActiveOrderNeverThrows() {
        val cats = listOf(cat(0, 1))
        val result = resolveActiveCategoryIndex(cats, true, 1, 1)
        // null or 0 are both acceptable, never throws
        assertTrue(result == null || result == 0)
    }

    @Test
    fun twoCategoriesActiveOrderOneReturnsIndexOne() {
        val cats = listOf(cat(0, 1), cat(1, 2))
        assertEquals(1, resolveActiveCategoryIndex(cats, true, 1, 2))
    }

    @Test
    fun showAllFalseMissingCurrentIdReturnsNull() {
        val cats = listOf(cat(0, 1), cat(1, 2))
        assertNull(resolveActiveCategoryIndex(cats, false, 0, 999))
    }
}