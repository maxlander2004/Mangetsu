package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.database.models.Category

/**
 * Pure helper that picks the active category index from a snapshot of the category list.
 *
 * Returns null when no matching category is found, so callers can fall back safely
 * instead of indexing into a stale or empty list.
 */
fun resolveActiveCategoryIndex(
    categories: List<Category>,
    showAll: Boolean,
    activeOrder: Int,
    currentCategoryId: Int,
): Int? {
    if (categories.isEmpty()) return null
    val index = categories.indexOfFirst {
        if (showAll) it.order == activeOrder else currentCategoryId == it.id
    }
    return if (index >= 0) index else null
}