package eu.kanade.tachiyomi.source.kotatsu

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Demographic
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.util.Locale

/**
 * Stable-id filter state for a Kotatsu source. Keys are stable ids (tag key,
 * enum name), never list positions, so presets restore exactly.
 */
@Serializable
data class KotatsuFilterState(
    val sort: String? = null,
    val locale: String? = null,
    val originalLocale: String? = null,
    val includedTags: Set<String> = emptySet(),
    val excludedTags: Set<String> = emptySet(),
    val states: Set<String> = emptySet(),
    val contentRatings: Set<String> = emptySet(),
    val types: Set<String> = emptySet(),
    val demographics: Set<String> = emptySet(),
    val year: Int = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN,
    val yearFrom: Int = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN,
    val yearTo: Int = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN,
    val author: String = "",
) {
    fun toSortOrder(parser: MangaParser): SortOrder {
        val idx = parser.availableSortOrders.indexOfFirst { it.name == sort }
        val fallback = parser.availableSortOrders.firstOrNull() ?: org.koitharu.kotatsu.parsers.model.SortOrder.POPULARITY
        return if (idx >= 0) parser.availableSortOrders.toList().getOrNull(idx) ?: fallback else fallback
    }

    fun toMangaListFilter(parser: MangaParser, opts: MangaListFilterOptions): MangaListFilter {
        val tagMap = opts.availableTags.associateBy { it.key }
        val tags = includedTags.mapNotNull { tagMap[it] }.toSet()
        val tagsExclude = excludedTags.mapNotNull { tagMap[it] }.toSet()
        val localeObj = locale?.let { l -> opts.availableLocales.firstOrNull { it.toString() == l } }
        val originalLocaleObj = originalLocale?.let { l -> opts.availableLocales.firstOrNull { it.toString() == l } }
        val statesSet = states.mapNotNull { n -> MangaState.values().firstOrNull { it.name == n } }.toSet()
        val ratingsSet = contentRatings.mapNotNull { n -> ContentRating.values().firstOrNull { it.name == n } }.toSet()
        val typesSet = types.mapNotNull { n -> ContentType.values().firstOrNull { it.name == n } }.toSet()
        val demosSet = demographics.mapNotNull { n -> Demographic.values().firstOrNull { it.name == n } }.toSet()
        return MangaListFilter(
            query = null,
            tags = tags,
            tagsExclude = tagsExclude,
            locale = localeObj,
            originalLocale = if (parser.filterCapabilities.isOriginalLocaleSupported) originalLocaleObj else null,
            states = statesSet,
            contentRating = ratingsSet,
            types = typesSet,
            demographics = demosSet,
            year = year,
            yearFrom = yearFrom,
            yearTo = yearTo,
            author = if (parser.filterCapabilities.isAuthorSearchSupported) author else "",
        )
    }

    companion object {
        fun fromFilterList(filters: FilterList, parser: MangaParser, opts: MangaListFilterOptions): KotatsuFilterState {
            // Delegate to the existing parser in the source by reading filter subclasses.
            // Re-implemented here using stable keys.
            var sort: String? = null
            var locale: String? = null
            var originalLocale: String? = null
            val includedTags = mutableSetOf<String>()
            val excludedTags = mutableSetOf<String>()
            val states = mutableSetOf<String>()
            val contentRatings = mutableSetOf<String>()
            val types = mutableSetOf<String>()
            val demographics = mutableSetOf<String>()
            var year = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN
            var yearFrom = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN
            var yearTo = org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN
            var author = ""

            for (f in filters) {
                when (f) {
                    is KotatsuCatalogueSource.SortFilter -> {
                        val idx = f.state.coerceIn(0, parser.availableSortOrders.size - 1)
                        sort = parser.availableSortOrders.toList().getOrNull(idx)?.name
                    }
                    is KotatsuCatalogueSource.LanguageFilter -> {
                        val idx = f.state
                        if (idx > 0 && idx - 1 < opts.availableLocales.size) {
                            locale = opts.availableLocales.toList().getOrNull(idx - 1)?.toString()
                        } else {
                            locale = null
                        }
                    }
                    is KotatsuCatalogueSource.OriginalLanguageFilter -> {
                        val idx = f.state
                        if (idx > 0 && idx - 1 < opts.availableLocales.size) {
                            originalLocale = opts.availableLocales.toList().getOrNull(idx - 1)?.toString()
                        } else {
                            originalLocale = null
                        }
                    }
                    is Filter.Group<*> -> {
                        val sub = f.state as? List<*> ?: emptyList<Any?>()
                        if (sub.any { it is KotatsuCatalogueSource.GenreFilter }) {
                            for (g in sub.filterIsInstance<KotatsuCatalogueSource.GenreFilter>()) {
                                val key = g.tag?.key ?: continue
                                when {
                                    g.isIncluded() -> includedTags.add(key)
                                    g.isExcluded() -> excludedTags.add(key)
                                }
                            }
                        } else {
                            val name = f.name.lowercase()
                            val targetSet: MutableSet<String>? = when {
                                name.contains("state") -> states
                                name.contains("content rating") -> contentRatings
                                name.contains("content type") -> types
                                name.contains("demographic") -> demographics
                                else -> null
                            }
                            if (targetSet != null) {
                                val optsList = when {
                                    name.contains("state") -> opts.availableStates.toList()
                                    name.contains("content rating") -> opts.availableContentRating.toList()
                                    name.contains("content type") -> opts.availableContentTypes.toList()
                                    name.contains("demographic") -> opts.availableDemographics.toList()
                                    else -> emptyList()
                                }
                                sub.forEachIndexed { i, cb ->
                                    if ((cb as? KotatsuCatalogueSource.CheckBoxFilter)?.state == true) {
                                        optsList.getOrNull(i)?.name?.let { targetSet.add(it) }
                                    }
                                }
                            }
                        }
                    }
                    is Filter.Text -> {
                        val fname = f.name.lowercase()
                        val y = f.state.toIntOrNull()
                        when {
                            fname.contains("year from") -> if (y != null) yearFrom = y
                            fname.contains("year to") -> if (y != null) yearTo = y
                            fname.contains("year") -> if (y != null) year = y
                            fname.contains("author") -> author = f.state
                        }
                    }
                    else -> {}
                }
            }
            return KotatsuFilterState(
                sort = sort,
                locale = locale,
                originalLocale = originalLocale,
                includedTags = includedTags,
                excludedTags = excludedTags,
                states = states,
                contentRatings = contentRatings,
                types = types,
                demographics = demographics,
                year = year,
                yearFrom = yearFrom,
                yearTo = yearTo,
                author = author,
            )
        }
    }
}
