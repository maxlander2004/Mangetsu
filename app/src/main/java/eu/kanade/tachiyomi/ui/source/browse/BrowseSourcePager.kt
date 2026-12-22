package eu.kanade.tachiyomi.ui.source.browse

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage

open class BrowseSourcePager(val source: CatalogueSource, val query: String, val filters: FilterList) : Pager() {

    override suspend fun requestNextPage() {
        val page = currentPage

        val mangasPage = if (query.isBlank() && filters.isEmpty()) {
            source.getPopularManga(page)
        } else {
            source.getSearchManga(page, query, filters)
        }

        if (mangasPage.mangas.isNotEmpty()) {
            onPageReceived(mangasPage)
        } else if (page > 1) {
            // A page after the first with no items means the list ended (or the source
            // repeats the same page). Show it as the end of the list, not as an error.
            onPageReceived(MangasPage(emptyList(), hasNextPage = false))
        } else {
            throw NoResultsException()
        }
    }
}
