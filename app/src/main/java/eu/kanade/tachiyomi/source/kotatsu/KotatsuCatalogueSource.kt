package eu.kanade.tachiyomi.source.kotatsu

import android.app.Application
import android.content.Context
import kotlinx.coroutines.launch
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.UserAgentPool
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.CatalogueSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.safeMemo
import eu.kanade.tachiyomi.util.text.cleanSourceText
import eu.kanade.tachiyomi.source.model.SManga
import co.touchlab.kermit.Logger
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Demographic
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import java.util.Locale

/**
 * Wraps a Kotatsu [MangaParser] as a Mihon/Yokai [CatalogueSource].
 *
 * This is a first-pass adapter. It maps the Kotatsu data model onto the
 * Mihon source model so the parser's manga can be browsed, searched and read
 * like any other source. It assumes the kotatsu-parsers library is on the
 * classpath (see the composite-build / dependency wiring).
 */
@OptIn(org.koitharu.kotatsu.parsers.InternalParsersApi::class)
class KotatsuCatalogueSource(
    private val parser: MangaParser,
    override val id: Long = generateId(parser.source.title, parser.source.locale),
) : HttpSource(), ConfigurableSource {

    private val pageMangaMap = object : LinkedHashMap<String, org.koitharu.kotatsu.parsers.model.MangaPage>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, org.koitharu.kotatsu.parsers.model.MangaPage>?): Boolean = size > 1024
    }

    private val skippedNullTitleLogged = java.util.concurrent.atomic.AtomicBoolean(false)

    // Kotatsu chapter ids keyed by manga url then chapter url, so a long series keeps
    // the ids of its oldest chapters and bulk restores do not evict each other.
    private val chapterIdMaps = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Long>>()

    private val publicUrlStore by lazy { Injekt.get<KotatsuPublicUrlStore>() }

    private val appContext: Context? by lazy { runCatching { Injekt.get<Application>() }.getOrNull() }

    private fun recordSuccess() {
        runCatching { SourceHealthStore.setUnhealthy(appContext ?: Injekt.get<Application>(), id, false) }
    }

    private fun recordError(method: String, url: String, e: Throwable) {
        if (e is javax.net.ssl.SSLException || e is javax.net.ssl.SSLHandshakeException) {
            Logger.e(e) { "Kotatsu source=$name method=$method url=$url SSL handshake failed (certs not bypassed)" }
        } else {
            Logger.e(e) { "Kotatsu source=$name method=$method url=$url" }
        }
        SourceErrorLog.log(appContext, name, method, url, e)
        val networkAvailable = isNetworkAvailable(appContext)
        // Only mark the source down on clear out-of-service signals (see SourceHealthStore.isSourceDown),
        // so a working source is not labelled "not working right now" because of a transient error.
        if (SourceHealthStore.isSourceDown(e, networkAvailable)) {
            runCatching { SourceHealthStore.setUnhealthy(appContext ?: Injekt.get<Application>(), id, true) }
        }
    }

    /** Returns the Kotatsu chapter id stored for [url] across all manga, if known. */
    fun kotatsuChapterId(url: String): Long? {
        for (m in chapterIdMaps.values) {
            m[url]?.let { return it }
        }
        return null
    }

    /** Returns the Kotatsu chapter id stored for [chapterUrl] of [mangaUrl], if known. */
    fun kotatsuChapterId(mangaUrl: String, chapterUrl: String): Long? =
        chapterIdMaps[mangaUrl]?.get(chapterUrl)

    /** The Kotatsu source descriptor. Its name is what Kotatsu backups store. */
    val kotatsuSource: ParserMangaSource
        get() = parser.source

    /** The Kotatsu id of the manga or chapter with this source-relative [url]. */
    fun kotatsuUid(url: String): Long = KotatsuUid.generate(kotatsuSource.name, url)

    override val name: String
        get() = parser.source.title

    override val lang: String
        get() = parser.source.locale

    override val supportsLatest: Boolean
        get() = true

    override val headers: Headers by lazy { parser.getRequestHeaders() }

    override val client: OkHttpClient by lazy {
        runCatching {
            network.client.newBuilder().apply {
                (parser as? okhttp3.Interceptor)?.let { addInterceptor(it) }
                    ?: Logger.w { "Kotatsu parser is not an interceptor: source=$name" }
            }.build()
        }.getOrElse { network.client }
    }

    override val baseUrl: String
        get() = run {
            val domain = parser.domain.trim()
            if (domain.isBlank()) ""
            else if (domain.contains("://")) domain.trimEnd('/')
            else "https://${domain.trim('/')}"
        }

    @Volatile
    private var filterOptionsCache: MangaListFilterOptions? = null
    @Volatile
    private var filterOptionsCacheTime: Long = 0L
    @Volatile
    private var activeSortOrder: SortOrder? = null
    @Volatile
    private var activeFilter: MangaListFilter = MangaListFilter.EMPTY

    // Per-request-key paging state (Fix 2/3/4 of infinite-scroll work).
    private val offsetMaps = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<Int, Int>>()
    private val seenUrls = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap.KeySetView<String, Boolean>>()
    private val lastRawPageSize = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val storedPopularOrder = java.util.concurrent.ConcurrentHashMap<String, SortOrder>()
    private val dupGuardLogged = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicBoolean>()

    private val filterPrefetchScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )
    @Volatile
    private var filterPrefetchRunning = false

    private fun requestKey(kind: String, query: String, filters: Any?): String =
        Companion.companionRequestKey(kind, query, filters)

    private fun lastPageSize(key: String): Int = lastRawPageSize.getOrDefault(key, 20)

    /** Public access to cached filter options. Always fetched off the main thread. */
    suspend fun kotatsuFilterOptions(): MangaListFilterOptions =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            loadFilterOptions(allowBlocking = true)
        }

    /** Public access to filter capabilities. */
    val kotatsuFilterCapabilities: org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
        get() = parser.filterCapabilities

    /** Public access to available sort orders. */
    val kotatsuAvailableSortOrders: Collection<org.koitharu.kotatsu.parsers.model.SortOrder>
        get() = parser.availableSortOrders

    /** Rebuild a [FilterList] from a stable-id state. */
    fun kotatsuFilterListFromState(state: KotatsuFilterState, opts: MangaListFilterOptions): FilterList {
        return applyStateToFilterList(state, opts)
    }

    private fun applyStateToFilterList(state: KotatsuFilterState, opts: MangaListFilterOptions): FilterList {
        val caps = parser.filterCapabilities
        val result = mutableListOf<Filter<*>>()
        for (f in getFilterList()) {
            when (f) {
                is SortFilter -> {
                    val idx = state.sort?.let { s -> parser.availableSortOrders.indexOfFirst { it.name == s } } ?: 0
                    result.add(SortFilter(f.name, f.values, if (idx < 0) 0 else idx))
                }
                is LanguageFilter -> {
                    val idx = if (state.locale == null) 0 else (opts.availableLocales.toList().indexOfFirst { it.toString() == state.locale } + 1).coerceAtLeast(0)
                    result.add(LanguageFilter(f.name, f.values, idx))
                }
                is OriginalLanguageFilter -> {
                    val idx = if (state.originalLocale == null) 0 else (opts.availableLocales.toList().indexOfFirst { it.toString() == state.originalLocale } + 1).coerceAtLeast(0)
                    result.add(OriginalLanguageFilter(f.name, f.values, idx))
                }
                is Filter.Group<*> -> {
                    val sub = f.state as? List<*> ?: emptyList<Any?>()
                    when {
                        sub.any { it is GenreFilter } -> {
                            val newSub = (sub as? List<GenreFilter>)?.map { g ->
                                val key = g.tag?.key
                                val ns = when {
                                    key != null && key in state.includedTags -> Filter.TriState.STATE_INCLUDE
                                    key != null && key in state.excludedTags -> Filter.TriState.STATE_EXCLUDE
                                    else -> Filter.TriState.STATE_IGNORE
                                }
                                GenreFilter(g.name, ns).apply { tag = g.tag }
                            } ?: sub
                            result.add(GroupFilter(f.name, newSub as List<Filter<*>>))
                        }
                        f.name.equals("State", ignoreCase = true) -> {
                            val newSub = (sub as? List<CheckBoxFilter>)?.map { cb ->
                                val name = opts.availableStates.firstOrNull { it.name.equals(cb.name, ignoreCase = true) }?.name
                                CheckBoxFilter(cb.name, name != null && name in state.states)
                            } ?: sub
                            result.add(GroupFilter(f.name, newSub as List<Filter<*>>))
                        }
                        f.name.equals("Content rating", ignoreCase = true) -> {
                            val newSub = (sub as? List<CheckBoxFilter>)?.map { cb ->
                                val name = opts.availableContentRating.firstOrNull { it.name.equals(cb.name, ignoreCase = true) }?.name
                                CheckBoxFilter(cb.name, name != null && name in state.contentRatings)
                            } ?: sub
                            result.add(GroupFilter(f.name, newSub as List<Filter<*>>))
                        }
                        f.name.equals("Content type", ignoreCase = true) -> {
                            val newSub = (sub as? List<CheckBoxFilter>)?.map { cb ->
                                val name = opts.availableContentTypes.firstOrNull { it.name.equals(cb.name, ignoreCase = true) }?.name
                                CheckBoxFilter(cb.name, name != null && name in state.types)
                            } ?: sub
                            result.add(GroupFilter(f.name, newSub as List<Filter<*>>))
                        }
                        f.name.equals("Demographic", ignoreCase = true) -> {
                            val newSub = (sub as? List<CheckBoxFilter>)?.map { cb ->
                                val name = opts.availableDemographics.firstOrNull { it.name.equals(cb.name, ignoreCase = true) }?.name
                                CheckBoxFilter(cb.name, name != null && name in state.demographics)
                            } ?: sub
                            result.add(GroupFilter(f.name, newSub as List<Filter<*>>))
                        }
                        else -> result.add(f)
                    }
                }
                is TextFilter -> {
                    val fname = f.name.lowercase()
                    val value = when {
                        fname.contains("year from") -> if (state.yearFrom == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.yearFrom.toString()
                        fname.contains("year to") -> if (state.yearTo == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.yearTo.toString()
                        fname.contains("year") -> if (state.year == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.year.toString()
                        fname.contains("author") -> state.author
                        else -> f.state
                    }
                    result.add(TextFilter(f.name, value))
                }
                else -> result.add(f)
            }
        }
        return FilterList(result)
    }

    /**
     * Filter options for the filter sheet. A cold cache normally means a network request, so
     * [getFilterList] must not wait for it: the UI gets the cached or empty list at once and the
     * real options are fetched in the background.
     */
    private fun loadFilterOptions(allowBlocking: Boolean = true): MangaListFilterOptions {
        val now = System.currentTimeMillis()
        val cached = filterOptionsCache
        if (cached != null && now - filterOptionsCacheTime < FILTER_CACHE_TTL_MS) {
            return cached
        }
        if (!allowBlocking) {
            prefetchFilterOptions()
            return cached ?: MangaListFilterOptions()
        }
        return try {
            val opts = kotlinx.coroutines.runBlocking { parser.getFilterOptions() }
            filterOptionsCache = opts
            filterOptionsCacheTime = now
            opts
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            cached ?: MangaListFilterOptions()
        }
    }

    /** Loads the options once in the background and fills the cache. */
    private fun prefetchFilterOptions() {
        if (filterPrefetchRunning) return
        filterPrefetchRunning = true
        filterPrefetchScope.launch {
            try {
                filterOptionsCache = parser.getFilterOptions()
                filterOptionsCacheTime = System.currentTimeMillis()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Keep the previous cache on failure.
            } finally {
                filterPrefetchRunning = false
            }
        }
    }

    // Filter subclasses so the existing SourceFilterSheet can render them.
    class SortFilter(name: String, values: Array<String>, state: Int = 0) : Filter.Select<String>(name, values, state)
    class LanguageFilter(name: String, values: Array<String>, state: Int = 0) : Filter.Select<String>(name, values, state)
    class OriginalLanguageFilter(name: String, values: Array<String>, state: Int = 0) : Filter.Select<String>(name, values, state)
    class GenreFilter(name: String, state: Int = Filter.TriState.STATE_IGNORE) : Filter.TriState(name, state) {
        var tag: MangaTag? = null
    }
    class CheckBoxFilter(name: String, state: Boolean = false) : Filter.CheckBox(name, state)
    class GroupFilter(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)
    class TextFilter(name: String, state: String = "") : Filter.Text(name, state)

    override fun getFilterList(): FilterList {
        // Never block: this can be called on the main thread when the filter sheet opens.
        val opts = loadFilterOptions(allowBlocking = false)
        val caps = parser.filterCapabilities
        val items = mutableListOf<Filter<*>>()

        // Sorting order.
        val sortValues = parser.availableSortOrders.map { sortName(it) }.toTypedArray()
        items.add(SortFilter("Sorting", sortValues, 0))

        // Language.
        if (opts.availableLocales.isNotEmpty()) {
            val langValues = (listOf("All languages") + opts.availableLocales.map { it.displayLanguage }).toTypedArray()
            items.add(LanguageFilter("Language", langValues, 0))
        }
        // Original language.
        if (caps.isOriginalLocaleSupported && opts.availableLocales.isNotEmpty()) {
            val langValues = (listOf("All languages") + opts.availableLocales.map { it.displayLanguage }).toTypedArray()
            items.add(OriginalLanguageFilter("Original language", langValues, 0))
        }

        // Genres: ALL tags, sorted A-Z (case-insensitive), de-duped by key.
        if (opts.availableTags.isNotEmpty()) {
            val uniqueTags = opts.availableTags
                .distinctBy { it.key }
                .sortedBy { it.title.lowercase() }
            val genreGroup = GroupFilter("Genres", uniqueTags.map { t ->
                GenreFilter(t.title).apply { tag = t }
            })
            items.add(genreGroup)
        }

        // State.
        if (opts.availableStates.isNotEmpty()) {
            val stateGroup = GroupFilter("State", opts.availableStates.map { s ->
                CheckBoxFilter(s.name.lowercase().replaceFirstChar { it.uppercase() })
            })
            // store mapping via tag? keep simple: states applied by name match later
            items.add(stateGroup)
        }

        // Content rating.
        if (opts.availableContentRating.isNotEmpty()) {
            val ratingGroup = GroupFilter("Content rating", opts.availableContentRating.map { r ->
                CheckBoxFilter(r.name.lowercase().replaceFirstChar { it.uppercase() })
            })
            items.add(ratingGroup)
        }

        // Content type.
        if (opts.availableContentTypes.isNotEmpty()) {
            val typeGroup = GroupFilter("Content type", opts.availableContentTypes.map { t ->
                CheckBoxFilter(t.name.lowercase().replaceFirstChar { it.uppercase() })
            })
            items.add(typeGroup)
        }

        // Demographic.
        if (opts.availableDemographics.isNotEmpty()) {
            val demoGroup = GroupFilter("Demographic", opts.availableDemographics.map { d ->
                CheckBoxFilter(d.name.lowercase().replaceFirstChar { it.uppercase() })
            })
            items.add(demoGroup)
        }

        // Year.
        if (caps.isYearSupported) {
            if (caps.isYearRangeSupported) {
                items.add(TextFilter("Year from"))
                items.add(TextFilter("Year to"))
            } else {
                items.add(TextFilter("Year"))
            }
        }
        // Author.
        if (caps.isAuthorSearchSupported) {
            items.add(TextFilter("Author"))
        }

        return FilterList(items)
    }

    private fun sortName(order: SortOrder): String = when (order) {
        SortOrder.POPULARITY -> "Popular"
        SortOrder.UPDATED -> "Updated"
        SortOrder.NEWEST -> "Newest"
        SortOrder.RATING -> "Rating"
        SortOrder.ALPHABETICAL -> "A-Z"
        SortOrder.RELEVANCE -> "Relevance"
        else -> order.name.lowercase().replaceFirstChar { it.uppercase() }
    }

    /** Converts the current filter selections into a MangaListFilter + SortOrder. */
    private fun filtersToMangaListFilter(filters: FilterList): Pair<SortOrder, MangaListFilter> {
        val caps = parser.filterCapabilities
        val opts = filterOptionsCache ?: MangaListFilterOptions()
        var sort = parser.availableSortOrders.firstOrNull() ?: org.koitharu.kotatsu.parsers.model.SortOrder.POPULARITY
        var tags = emptySet<MangaTag>()
        var tagsExclude = emptySet<MangaTag>()
        var locale: Locale? = null
        var originalLocale: Locale? = null
        var states = emptySet<MangaState>()
        var contentRating = emptySet<ContentRating>()
        var types = emptySet<ContentType>()
        var demographics = emptySet<Demographic>()
        var year = YEAR_UNKNOWN
        var yearFrom = YEAR_UNKNOWN
        var yearTo = YEAR_UNKNOWN
        var author = ""

        for (f in filters) {
            when (f) {
                is SortFilter -> {
                    val idx = f.state.coerceIn(0, parser.availableSortOrders.size - 1)
                    sort = parser.availableSortOrders.toList().getOrNull(idx) ?: sort
                }
                is LanguageFilter -> {
                    val idx = f.state
                    if (idx > 0 && idx - 1 < opts.availableLocales.size) {
                        locale = opts.availableLocales.toList().getOrNull(idx - 1)
                    } else {
                        locale = null
                    }
                }
                is OriginalLanguageFilter -> {
                    val idx = f.state
                    if (idx > 0 && idx - 1 < opts.availableLocales.size) {
                        originalLocale = opts.availableLocales.toList().getOrNull(idx - 1)
                    } else {
                        originalLocale = null
                    }
                }
                is Filter.Group<*> -> {
                    val sub = f.state as? List<*> ?: emptyList<Any?>()
                    // Identify groups by their stable name, never by size.
                    val groupName = f.name
                    when {
                        sub.any { it is GenreFilter } -> {
                            tags = sub.filterIsInstance<GenreFilter>().filter { it.isIncluded() }.mapNotNull { it.tag }.toSet()
                            tagsExclude = sub.filterIsInstance<GenreFilter>().filter { it.isExcluded() }.mapNotNull { it.tag }.toSet()
                        }
                        groupName.equals("State", ignoreCase = true) -> {
                            states = sub.filterIsInstance<CheckBoxFilter>()
                                .filter { it.state }
                                .mapNotNull { cb -> opts.availableStates.firstOrNull { it.name.equals(cb.name, ignoreCase = true) } }
                                .toSet()
                        }
                        groupName.equals("Content rating", ignoreCase = true) -> {
                            contentRating = sub.filterIsInstance<CheckBoxFilter>()
                                .filter { it.state }
                                .mapNotNull { cb -> opts.availableContentRating.firstOrNull { it.name.equals(cb.name, ignoreCase = true) } }
                                .toSet()
                        }
                        groupName.equals("Content type", ignoreCase = true) -> {
                            types = sub.filterIsInstance<CheckBoxFilter>()
                                .filter { it.state }
                                .mapNotNull { cb -> opts.availableContentTypes.firstOrNull { it.name.equals(cb.name, ignoreCase = true) } }
                                .toSet()
                        }
                        groupName.equals("Demographic", ignoreCase = true) -> {
                            demographics = sub.filterIsInstance<CheckBoxFilter>()
                                .filter { it.state }
                                .mapNotNull { cb -> opts.availableDemographics.firstOrNull { it.name.equals(cb.name, ignoreCase = true) } }
                                .toSet()
                        }
                    }
                }
                is TextFilter -> {
                    val fname = f.name.lowercase()
                    if (fname.contains("year from") && caps.isYearRangeSupported) {
                        val y = f.state.toIntOrNull()
                        if (y != null) yearFrom = y
                    } else if (fname.contains("year to") && caps.isYearRangeSupported) {
                        val y = f.state.toIntOrNull()
                        if (y != null) yearTo = y
                    } else if (fname.contains("year") && caps.isYearSupported) {
                        val y = f.state.toIntOrNull()
                        if (y != null) year = y
                    }
                    if (fname.contains("author") && caps.isAuthorSearchSupported) {
                        author = f.state.trim()
                    }
                }
                else -> {}
            }
        }
        // Swap inverted year range.
        if (yearFrom != org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN && yearTo != org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN && yearFrom > yearTo) {
            val t = yearFrom; yearFrom = yearTo; yearTo = t
        }
        // Year range: if two text fields named from/to are not present, keep year.
        val filter = MangaListFilter(
            query = null,
            tags = tags,
            tagsExclude = tagsExclude,
            locale = locale,
            originalLocale = if (caps.isOriginalLocaleSupported) originalLocale else null,
            states = states,
            contentRating = contentRating,
            types = types,
            demographics = demographics,
            year = year,
            yearFrom = yearFrom,
            yearTo = yearTo,
            author = if (caps.isAuthorSearchSupported) author.trim() else "",
        )
        return sort to filter
    }

    private val popularFallbackNotes = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** Returns the note shown when Popular had to fall back to another order. */
    fun popularFallbackNote(): String? = popularFallbackNotes[id]

    override suspend fun getPopularManga(page: Int): MangasPage {
        val key = requestKey("popular", "", activeFilter)
        return tryDomainFallback(baseUrl) {
            // Reset paging state on page 1 (pull to refresh / new filter).
            if (page == 1) {
                offsetMaps.remove(key)
                seenUrls.remove(key)
                storedPopularOrder.remove(key)
            }
            val offset = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }[page]
                ?: ((page - 1) * lastPageSize(key))
            try {
                val supported = parser.availableSortOrders
                val ordered = buildList {
                    if (SortOrder.POPULARITY in supported) add(SortOrder.POPULARITY)
                    listOf(SortOrder.UPDATED, SortOrder.NEWEST, SortOrder.RATING).forEach { order ->
                        if (order in supported && order !in this) add(order)
                    }
                    supported.forEach { order ->
                        if (order !in this) add(order)
                    }
                }.ifEmpty { listOf(SortOrder.POPULARITY) }

                // Fix 4: use stored order on later pages; only run fallback on page 1.
                val stored = storedPopularOrder[key]
                val ordersToTry = if (page == 1 || stored == null) ordered else listOf(stored)

                var lastError: Throwable? = null
                var popularEmpty = false
                for (order in ordersToTry) {
                    try {
                        val rawList = parser.getList(offset, order, activeFilter)
                        val rawCount = rawList.size
                        if (rawCount == 0) {
                            co.touchlab.kermit.Logger.w {
                                "Kotatsu source=$name: empty list page=$page offset=$offset order=$order query=${activeFilter.query}"
                            }
                        }
                        val mangasAll = rawList.map(::toSManga)
                        val mangas = mangasAll.filter { manga ->
                            if (manga.title.cleanSourceText().isNullOrBlank()) {
                                if (skippedNullTitleLogged.compareAndSet(false, true)) {
                                    co.touchlab.kermit.Logger.w { "Kotatsu source=$name: skipping manga with blank/null title" }
                                }
                                false
                            } else {
                                manga.title = manga.title.cleanSourceText()!!
                                true
                            }
                        }
                        if (order == SortOrder.POPULARITY && mangas.isEmpty()) {
                            popularEmpty = true
                        }
                        // Duplicate guard (Fix 3).
                        val seen = seenUrls.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                        val newUrls = mangas.map { it.url }.filter { it !in seen }
                        val allDup = mangas.isNotEmpty() && newUrls.isEmpty()
                        if (allDup) {
                            val flag = dupGuardLogged.getOrPut(key) { java.util.concurrent.atomic.AtomicBoolean(false) }
                            if (flag.compareAndSet(false, true)) {
                                co.touchlab.kermit.Logger.w { "Kotatsu source=$name: parser returns the same page again" }
                            }
                        }
                        val keptMangas = if (allDup) emptyList() else mangas.filter { it.url !in seen }.ifEmpty { mangas }
                        // Record new seen urls.
                        mangas.forEach { seen.add(it.url) }

                        if (mangas.isNotEmpty() || order == ordersToTry.last()) {
                            if (order != SortOrder.POPULARITY && popularEmpty) {
                                popularFallbackNotes[id] = "Popular is not available for this source; showing ${order.name.lowercase()}"
                            } else if (order == SortOrder.POPULARITY) {
                                popularFallbackNotes.remove(id)
                            }
                            // Store chosen order for later pages.
                            storedPopularOrder[key] = order

                            // Record offset for next page.
                            val map = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }
                            map[page + 1] = offset + rawCount
                            if (rawCount > 0) lastRawPageSize[key] = rawCount

                            recordSuccess()
                            val hasNext = rawCount > 0 && !allDup
                            return@tryDomainFallback MangasPage(keptMangas, hasNext)
                        }
                    } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                        lastError = e
                        recordError("getList", baseUrl, e)
                    }
                }
                lastError?.let { e ->
                    throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
                }
                recordSuccess()
                MangasPage(emptyList(), false)
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val key = requestKey("latest", "", activeFilter)
        return tryDomainFallback(baseUrl) {
            if (page == 1) {
                offsetMaps.remove(key)
                seenUrls.remove(key)
            }
            val offset = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }[page]
                ?: ((page - 1) * lastPageSize(key))
            try {
                val rawList = parser.getList(offset, SortOrder.NEWEST, activeFilter)
                val rawCount = rawList.size
                if (rawCount == 0) {
                    co.touchlab.kermit.Logger.w {
                        "Kotatsu source=$name: empty list page=$page offset=$offset order=NEWEST"
                    }
                }
                val mangas = rawList.map(::toSManga).filter { manga ->
                    if (manga.title.cleanSourceText().isNullOrBlank()) {
                        if (skippedNullTitleLogged.compareAndSet(false, true)) {
                            co.touchlab.kermit.Logger.w { "Kotatsu source=$name: skipping manga with blank/null title" }
                        }
                        false
                    } else {
                        manga.title = manga.title.cleanSourceText()!!
                        true
                    }
                }
                val seen = seenUrls.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                val allDup = mangas.isNotEmpty() && mangas.all { it.url in seen }
                if (allDup) {
                    val flag = dupGuardLogged.getOrPut(key) { java.util.concurrent.atomic.AtomicBoolean(false) }
                    if (flag.compareAndSet(false, true)) {
                        co.touchlab.kermit.Logger.w { "Kotatsu source=$name: parser returns the same page again" }
                    }
                }
                val keptMangas = if (allDup) emptyList() else mangas.filter { it.url !in seen }.ifEmpty { mangas }
                mangas.forEach { seen.add(it.url) }

                val map = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }
                map[page + 1] = offset + rawCount
                if (rawCount > 0) lastRawPageSize[key] = rawCount

                recordSuccess()
                val hasNext = rawCount > 0 && !allDup
                MangasPage(keptMangas, hasNext)
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val key = requestKey("search", query, filters)
        return tryDomainFallback(baseUrl) {
            if (page == 1) {
                offsetMaps.remove(key)
                seenUrls.remove(key)
            }
            val offset = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }[page]
                ?: ((page - 1) * lastPageSize(key))
            val (parsedOrder, parsedFilterBase) = filtersToMangaListFilter(filters)
            val searchWithFilters = parser.filterCapabilities.isSearchWithFiltersSupported
            val finalFilter = if (query.isNotBlank() && parsedFilterBase.hasNonSearchOptions() && !searchWithFilters) {
                // Source cannot search and filter at the same time; drop filters but keep query.
                MangaListFilter(query = query)
            } else {
                parsedFilterBase.copy(query = query.takeIf { it.isNotBlank() } ?: parsedFilterBase.query)
            }
            val order = if (query.isNotBlank()) SortOrder.RELEVANCE else parsedOrder
            activeFilter = finalFilter
            activeSortOrder = order
            try {
                val rawList = parser.getList(offset, order, finalFilter)
                val rawCount = rawList.size
                if (rawCount == 0) {
                    co.touchlab.kermit.Logger.w {
                        "Kotatsu source=$name: empty list page=$page offset=$offset order=$order query=${finalFilter.query}"
                    }
                }
                val mangas = rawList.map(::toSManga).filter { manga ->
                    if (manga.title.cleanSourceText().isNullOrBlank()) {
                        if (skippedNullTitleLogged.compareAndSet(false, true)) {
                            co.touchlab.kermit.Logger.w { "Kotatsu source=$name: skipping manga with blank/null title" }
                        }
                        false
                    } else {
                        manga.title = manga.title.cleanSourceText()!!
                        true
                    }
                }
                val seen = seenUrls.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                val allDup = mangas.isNotEmpty() && mangas.all { it.url in seen }
                if (allDup) {
                    val flag = dupGuardLogged.getOrPut(key) { java.util.concurrent.atomic.AtomicBoolean(false) }
                    if (flag.compareAndSet(false, true)) {
                        co.touchlab.kermit.Logger.w { "Kotatsu source=$name: parser returns the same page again" }
                    }
                }
                val keptMangas = if (allDup) emptyList() else mangas.filter { it.url !in seen }.ifEmpty { mangas }
                mangas.forEach { seen.add(it.url) }

                val map = offsetMaps.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }
                map[page + 1] = offset + rawCount
                if (rawCount > 0) lastRawPageSize[key] = rawCount

                recordSuccess()
                val hasNext = rawCount > 0 && !allDup
                MangasPage(keptMangas, hasNext)
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }
    override fun setupPreferenceScreen(screen: androidx.preference.PreferenceScreen) {
        val context = screen.context
        val prefs = context.getSharedPreferences("kotatsu_source_config", android.content.Context.MODE_PRIVATE)
        val sourceName = name
        val prefix = sourceName + ":"
        val keys = mutableListOf<org.koitharu.kotatsu.parsers.config.ConfigKey<*>>()
        runCatching { parser.onCreateConfig(keys) }
        if (keys.none { it is org.koitharu.kotatsu.parsers.config.ConfigKey.Domain }) {
            keys.add(0, parser.configKeyDomain)
        }

        for (key in keys) {
            when (key) {
                is org.koitharu.kotatsu.parsers.config.ConfigKey.Domain -> {
                    val lp = androidx.preference.ListPreference(context).apply {
                        this.key = prefix + key.key
                        title = "Domain"
                        entries = key.presetValues.map { it as CharSequence }.toTypedArray()
                        entryValues = key.presetValues.map { it as CharSequence }.toTypedArray()
                        setDefaultValue(key.defaultValue)
                        summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.ListPreference> { pref ->
                            prefs.getString(pref.key, key.defaultValue)
                        }
                    }
                    screen.addPreference(lp)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.ShowSuspiciousContent -> {
                    val sp = androidx.preference.SwitchPreferenceCompat(context).apply {
                        this.key = prefix + key.key
                        title = "Show suspicious content"
                        setDefaultValue(key.defaultValue)
                    }
                    screen.addPreference(sp)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.UserAgent -> {
                    val keyName = prefix + key.key
                    val presetPref = androidx.preference.ListPreference(context).apply {
                        this.key = keyName + "_preset"
                        title = "UserAgent preset"
                        val pool = eu.kanade.tachiyomi.network.UserAgentPool
                        val entries = mutableListOf<String>()
                        val values = mutableListOf<String>()
                        entries.add("Custom (type below)"); values.add("")
                        pool.FALLBACK_ORDER.forEach { p ->
                            val ua = pool.build(context, p).userAgent
                            entries.add(p.name.replace('_', ' '))
                            values.add(ua)
                        }
                        this.entries = entries.toTypedArray()
                        entryValues = values.toTypedArray()
                        setOnPreferenceChangeListener { _, newValue ->
                            val v = newValue as? String
                            if (!v.isNullOrBlank()) {
                                prefs.edit().putString(keyName, v).apply()
                            }
                            true
                        }
                    }
                    screen.addPreference(presetPref)
                    val ep = androidx.preference.EditTextPreference(context).apply {
                        this.key = keyName
                        title = "UserAgent header"
                        setDefaultValue(key.defaultValue)
                        summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.EditTextPreference> { pref ->
                            val v = prefs.getString(pref.key, key.defaultValue)
                            if (v.isNullOrBlank()) "Default: ${runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrNull() ?: ""}"
                            else v
                        }
                    }
                    screen.addPreference(ep)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.SplitByTranslations -> {
                    val sp = androidx.preference.SwitchPreferenceCompat(context).apply {
                        this.key = prefix + key.key
                        title = "Split by translations"
                        setDefaultValue(key.defaultValue)
                    }
                    screen.addPreference(sp)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.PreferredImageServer -> {
                    val lp = androidx.preference.ListPreference(context).apply {
                        this.key = prefix + key.key
                        title = "Image server"
                        val vals = (key.presetValues.values.filterNotNull())
                        entries = vals.toTypedArray()
                        entryValues = vals.toTypedArray()
                        setDefaultValue(key.defaultValue)
                    }
                    screen.addPreference(lp)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.DisableUpdateChecking -> {
                    val sp = androidx.preference.SwitchPreferenceCompat(context).apply {
                        this.key = prefix + key.key
                        title = "Disable update checking"
                        setDefaultValue(key.defaultValue)
                    }
                    screen.addPreference(sp)
                }
                is org.koitharu.kotatsu.parsers.config.ConfigKey.InterceptCloudflare -> {
                    val sp = androidx.preference.SwitchPreferenceCompat(context).apply {
                        this.key = prefix + key.key
                        title = "Intercept Cloudflare"
                        setDefaultValue(key.defaultValue)
                    }
                    screen.addPreference(sp)
                }
                else -> { /* ignore unknown */ }
            }
        }
    }


    override suspend fun getMangaDetails(manga: SManga): SManga {
        return tryDomainFallback(manga.url) {
            try {
                val parsed = fetchDetailsWithFallback(manga)
                recordSuccess()
                toSManga(parsed).apply { initialized = true }
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                recordError("getDetails", manga.url, e)
                val readable = if (name.contains("MangaDex", ignoreCase = true) &&
                    (e.message.orEmpty().trimStart().startsWith("<") || e.message.orEmpty().contains("<!doctype", ignoreCase = true))
                ) {
                    "MangaDex could not be reached from your network"
                } else if (isHttp404(e)) {
                    "HTTP 404 on ${manga.url}. The site may have moved or the parser is out of date"
                } else {
                    e.toReadableMessage()
                }
                throw Exception(readable, e)
            }
        }
    }

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        return tryDomainFallback(manga.url) {
            try {
                val parsed = fetchDetailsWithFallback(manga)
                val parsedChapters = parsed.chapters.orEmpty()
                val idMap = chapterIdMaps.getOrPut(manga.url) { java.util.concurrent.ConcurrentHashMap() }
                parsedChapters.forEach { idMap[it.url] = it.id }
                co.touchlab.kermit.Logger.d { "Kotatsu chapter ids (first 5): ${idMap.entries.take(5)}" }
                val chapters = parsedChapters.map(::toSChapter)
                val hasDates = chapters.any { it.date_upload > 0L }
                val hasNumbers = chapters.any { it.chapter_number > 0f }
                recordSuccess()
                if (!hasDates && !hasNumbers) {
                    chapters.reversed()
                } else {
                    chapters.sortedWith(
                        compareByDescending<SChapter> { it.date_upload }
                            .thenByDescending { it.chapter_number },
                    )
                }
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                recordError("getChapterList", manga.url, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on ${manga.url}. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }

    /**
     * Resolves the manga by its url first; if that fails (or yields no chapters),
     * fall back to a title-based search so imported entries whose url points at
     * the original source still load through the Kotatsu parser.
     */
    private suspend fun fetchDetailsWithFallback(manga: SManga): org.koitharu.kotatsu.parsers.model.Manga {
        // Normalise the url: trim whitespace.
        manga.url = manga.url.trim()
        return try {
            val parsed = parser.getDetails(toManga(manga))
            if (parsed.chapters.isNullOrEmpty()) throw IllegalStateException("No chapters")
            parsed
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val resolved = findMangaByTitle(manga.title)
            if (resolved != null) {
                manga.url = resolved.url.trim()
                manga.thumbnail_url = resolved.coverUrl?.takeIf { it.isNotBlank() } ?: resolved.largeCoverUrl?.takeIf { it.isNotBlank() } ?: manga.thumbnail_url
                try {
                    parser.getDetails(resolved)
                } catch (e2: Throwable) {
                    recordError("getDetails", resolved.url, e2)
                    throw Exception(e2.toReadableMessage(), e2)
                }
            } else {
                recordError("getDetails", manga.url, e)
                throw Exception(e.toReadableMessage(), e)
            }
        }
    }

    private suspend fun findMangaByTitle(title: String): org.koitharu.kotatsu.parsers.model.Manga? {
        if (title.isBlank()) return null
        return try {
            val query = org.koitharu.kotatsu.parsers.model.MangaListFilter(query = title)
            val results = parser.getList(0, org.koitharu.kotatsu.parsers.model.SortOrder.RELEVANCE, query)
            // Require an exact (case-insensitive) title match; never silently open
            // the first search result, which could be the wrong manga.
            results.firstOrNull { it.title.equals(title, ignoreCase = true) }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return try {
            val kotatsuChapter = toMangaChapter(chapter)
            val pages = parser.getPages(kotatsuChapter)
            if (pages.isEmpty()) throw Exception("source returned no pages")
            pages.forEach { pageMangaMap[it.url] = it }
            // Resolve image URLs lazily via getImageUrl instead of calling getPageUrl for
            // every page up front, which previously meant N network calls before reading.
            pages.mapIndexed { index, page ->
                Page(
                    index = index,
                    url = page.url,
                    imageUrl = null,
                )
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            recordError("getPages", chapter.url, e)
            val message = if (e.message.orEmpty().contains("source returned no pages", ignoreCase = true)) {
                "source returned no pages"
            } else {
                e.toReadableMessage()
            }
            throw Exception(message, e)
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        val mangaPage = pageMangaMap[page.url]
            ?: org.koitharu.kotatsu.parsers.model.MangaPage(
                id = page.url.hashCode().toLong(),
                url = page.url,
                preview = null,
                source = parser.source,
            )
        return try {
            parser.getPageUrl(mangaPage)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            recordError("getPageUrl", page.url, e)
            val fallback = page.imageUrl ?: page.url
            if (looksLikeImageUrl(fallback)) {
                fallback
            } else {
                throw Exception("Could not resolve image URL: ${e.toReadableMessage()}", e)
            }
        }
    }

    /** Builds a cover request with the same headers/Referer logic as page images. */
    fun coverRequest(url: String): Request {
        val resolved = Companion.resolveCoverUrl(baseUrl, url)
        val referer = "$baseUrl/"
        val builder = parser.getRequestHeaders().newBuilder()
        builder.set("Referer", referer)
        if (builder["User-Agent"].isNullOrBlank()) {
            builder.set("User-Agent", network.defaultUserAgent)
        }
        // Cookies are added by the shared CookieJar, so a fresh cf_clearance is always sent.
        return GET(resolved, builder.build())
    }

    override fun imageRequest(page: Page): Request {
        val url = page.imageUrl ?: page.url
        // Use the site base URL as Referer first: some CDNs reject a Referer that
        // points at the image host.
        val referer = "$baseUrl/"
        val builder = parser.getRequestHeaders().newBuilder()
        builder.set("Referer", referer)
        if (builder["User-Agent"].isNullOrBlank()) {
            builder.set("User-Agent", network.defaultUserAgent)
        }
        // Cookies are added by the shared CookieJar, so a fresh cf_clearance is always sent.
        return GET(url, builder.build())
    }

    override suspend fun getImage(page: Page): okhttp3.Response {
        val request = imageRequest(page)
        Logger.d { "Kotatsu image request: ${request.url} headers=${request.headers}" }
        return try {
            val response = client.newCachelessCallWithProgress(request, page).awaitSuccess()
            if (response.code == 403) {
                val reqHeaders = request.headers.names().joinToString { "$it=${if (it.equals("Cookie", true)) "[redacted]" else request.header(it)}" }
                val respHeaders = "Server=${response.header("Server")}, cf-ray=${response.header("cf-ray")}, cf-mitigated=${response.header("cf-mitigated")}, Content-Type=${response.header("Content-Type")}"
                val body = runCatching { response.peekBody(200).string() }.getOrDefault("")
                Logger.e { "Kotatsu 403: url=${request.url} requestHeaders=$reqHeaders responseHeaders=$respHeaders body=${body.take(200)}" }
                SourceErrorLog.log(appContext, name, "getImage", request.url.toString(), IllegalStateException("HTTP 403 url=${request.url} cf-mitigated=${response.header("cf-mitigated")}"))
                val cfMitigated = response.header("cf-mitigated")
                if (cfMitigated == "challenge" || body.contains("Just a moment", ignoreCase = true)) {
                    Logger.e { "Kotatsu 403 Cloudflare challenge: ${request.url}" }
                }
            }
            val contentType = response.body?.contentType()
            if (contentType?.type != "image") {
                val snippet = runCatching { response.peekBody(200).string() }.getOrDefault("")
                Logger.e { "Kotatsu image non-image: source=$name code=${response.code} url=${request.url} type=$contentType body=${snippet.take(200)}" }
                SourceErrorLog.log(appContext, name, "getImage", request.url.toString(), IllegalStateException("Non-image response code=${response.code} type=$contentType"))
                response.close()
                throw java.io.IOException("Source returned ${response.code} $contentType instead of an image: ${snippet.take(100)}")
            } else {
                Logger.d { "Kotatsu image response: code=${response.code} url=${request.url}" }
            }
            response
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            recordError("getImage", request.url.toString(), e)
            throw e
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): eu.kanade.tachiyomi.source.model.SMangaUpdate {
        val updatedManga = if (fetchDetails) getMangaDetails(manga) else manga
        val updatedChapters = if (fetchChapters) getChapterList(manga) else chapters
        return eu.kanade.tachiyomi.source.model.SMangaUpdate(updatedManga, updatedChapters)
    }

    // ---------- mapping ----------

    private fun toSManga(manga: Manga): SManga = SManga.create().apply {
        runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, manga.url, manga.publicUrl) }
        url = manga.url
        title = manga.title.cleanSourceText().orEmpty()
        author = manga.authors.joinToString(", ").cleanSourceText()
        description = manga.description.cleanSourceText()
        genre = manga.tags.map(MangaTag::title).joinToString(", ").cleanSourceText()
        thumbnail_url = manga.coverUrl?.takeIf { it.isNotBlank() } ?: manga.largeCoverUrl
        status = when (manga.state) {
            MangaState.ONGOING -> SManga.ONGOING
            MangaState.FINISHED -> SManga.COMPLETED
            MangaState.ABANDONED -> SManga.CANCELLED
            MangaState.PAUSED -> SManga.ON_HIATUS
            MangaState.UPCOMING -> SManga.PUBLISHING_FINISHED
            MangaState.RESTRICTED -> SManga.UNKNOWN
            null -> SManga.UNKNOWN
        }
        initialized = manga.chapters != null
    }

    private suspend fun resolvePublicUrl(manga: SManga): String {
        runCatching { publicUrlStore.get(this@KotatsuCatalogueSource.id, manga.url) }?.getOrNull()?.let { return it }
        val url = manga.url.trim()
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, url, url) }
            return url
        }
        if (url.startsWith("/")) {
            val absolute = "https://${parser.domain.trimEnd('/')}$url"
            runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, url, absolute) }
            return absolute
        }
        // Bare id (Webtoons): search the same source by title before failing.
        val found = findMangaByTitle(manga.title)
        if (found != null && found.publicUrl.isNotBlank()) {
            runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, url, found.publicUrl) }
            runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, found.url, found.publicUrl) }
            return found.publicUrl
        }
        if (url.all { it.isDigit() }) {
            throw IllegalStateException("Missing public URL for ${manga.title}")
        }
        val absolute = "https://${parser.domain.trimEnd('/')}/$url"
        runCatching { publicUrlStore.put(this@KotatsuCatalogueSource.id, url, absolute) }
        return absolute
    }

    private suspend fun toManga(manga: SManga): Manga {
        // Reconstruct a minimal Manga for parser calls. The parser identifies
        // manga by url + source, so title/id are filled with placeholders.
        val resolvedPublicUrl = resolvePublicUrl(manga)
        return Manga(
            id = 0L,
            title = manga.title,
            altTitles = emptySet<String>(),
            url = manga.url,
            publicUrl = resolvedPublicUrl,
            rating = 0f,
            contentRating = null,
            coverUrl = manga.thumbnail_url,
            tags = manga.genre?.split(",")?.mapNotNull { g ->
                g.trim().takeIf { it.isNotBlank() }?.let { org.koitharu.kotatsu.parsers.model.MangaTag(key = it, title = it, source = parser.source) }
            }?.toSet() ?: emptySet(),
            state = when (manga.status) {
                SManga.ONGOING -> org.koitharu.kotatsu.parsers.model.MangaState.ONGOING
                SManga.COMPLETED -> org.koitharu.kotatsu.parsers.model.MangaState.FINISHED
                SManga.CANCELLED -> org.koitharu.kotatsu.parsers.model.MangaState.ABANDONED
                SManga.ON_HIATUS -> org.koitharu.kotatsu.parsers.model.MangaState.PAUSED
                else -> null
            },
            authors = setOfNotNull(manga.author),
            largeCoverUrl = manga.thumbnail_url,
            description = manga.description,
            chapters = null,
            source = parser.source,
        )
    }

    private fun toSChapter(chapter: MangaChapter): SChapter = SChapter.create().apply {
        url = chapter.url
        val cleanedTitle = chapter.title.cleanSourceText()
        val cleanedName = chapter.name.cleanSourceText()
        val baseTitle = cleanedTitle ?: cleanedName
        val chapterLabel = if (baseTitle.isNullOrBlank() || baseTitle.equals("null", ignoreCase = true)) {
            if (chapter.number > 0f) {
                "Chapter " + if (chapter.number == chapter.number.toInt().toFloat()) chapter.number.toInt().toString() else chapter.number.toString()
            } else {
                "Chapter"
            }
        } else {
            baseTitle
        }
        val stripped = chapterLabel.replace(Regex("(?i)(\\s*[:\\-]\\s*null|\\s+null)\\s*$"), "").trim()
        name = buildString {
            append(if (stripped.isBlank()) "Chapter" else stripped)
            if (chapter.volume > 0) append(" (Vol. ${chapter.volume})")
        }
        date_upload = chapter.uploadDate
        chapter_number = chapter.number
        scanlator = listOfNotNull(chapter.scanlator?.cleanSourceText(), chapter.branch?.cleanSourceText())
            .joinToString(" / ").cleanSourceText()
        // Persist the Kotatsu chapter id so downloads keep working after an app
        // restart, when the in-memory id map is empty.
        memo = kotlinx.serialization.json.JsonObject(
            mapOf("kotatsuChapterId" to kotlinx.serialization.json.JsonPrimitive(chapter.id)),
        )
    }

    private fun toMangaChapter(chapter: SChapter): MangaChapter {
        val memoId = runCatching {
            chapter.safeMemo()["kotatsuChapterId"]?.let { element ->
                (element as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
            }
        }.getOrNull()
        val resolvedId = memoId ?: kotatsuChapterId(chapter.url) ?: 0L
        return MangaChapter(
            id = resolvedId,
            title = chapter.name,
            number = chapter.chapter_number,
            volume = 0,
            url = chapter.url,
            scanlator = chapter.scanlator,
            uploadDate = chapter.date_upload,
            branch = null,
            source = parser.source,
        )
    }

    private fun looksLikeImageUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
    }

    private fun isHttp404(e: Throwable): Boolean {
        val msg = e.message.orEmpty()
        if (msg.contains("404")) return true
        return e.cause?.let { isHttp404(it) } == true
    }

    private fun setDomainPref(domain: String) {
        appContext?.getSharedPreferences("kotatsu_source_config", android.content.Context.MODE_PRIVATE)
            ?.edit()?.putString(parser.source.name + ":domain", domain)?.apply()
    }

    private suspend fun <T> tryDomainFallback(url: String, action: suspend () -> T): T {
        val presets = parser.configKeyDomain.presetValues.toList()
        val original = parser.domain
        // First try the current domain.
        try {
            return action()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (!isHttp404(e) || presets.size <= 1) throw e
        }
        // Try each alternate domain.
        for (candidate in presets) {
            if (candidate == original) continue
            setDomainPref(candidate)
            try {
                return action()
            } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                if (!isHttp404(e)) {
                    setDomainPref(original)
                    throw e
                }
            }
        }
        setDomainPref(original)
        throw Exception("HTTP 404 on $url. The site may have moved or the parser is out of date")
    }

    companion object {
        private const val PAGE_SIZE = 30
        private const val FILTER_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

        /** Resolves a possibly relative cover URL against the source base URL. */
        fun requestKeyForTest(kind: String, query: String, filters: Any?): String =
            companionRequestKey(kind, query, filters)

        fun hasNextForTest(rawCount: Int, allDup: Boolean): Boolean = hasNextResult(rawCount, allDup)

        fun nextOffsetForTest(currentOffset: Int, rawCount: Int): Int = nextOffset(currentOffset, rawCount)

        fun companionRequestKey(kind: String, query: String, filters: Any?): String =
            "$kind|$query|${filters?.toString().orEmpty()}"

        // Pure helpers for infinite-scroll decisions, exposed for unit tests.
        fun hasNextResult(rawCount: Int, allDup: Boolean): Boolean = rawCount > 0 && !allDup

        fun nextOffset(currentOffset: Int, rawCount: Int): Int = currentOffset + rawCount

        fun resolveCoverUrl(baseUrl: String, url: String): String {
            if (url.startsWith("http", ignoreCase = true)) return url
            val base = baseUrl.trimEnd('/')
            return if (url.startsWith("/")) "$base$url" else "$base/$url"
        }

        private fun generateId(name: String, lang: String): Long {
            val key = "${name.lowercase()}/$lang/1"
            val bytes = java.security.MessageDigest.getInstance("MD5").digest(key.toByteArray())
            return (0..7).map { bytes[it].toLong() and 0xff shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
        }
    }
}
