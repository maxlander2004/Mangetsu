package eu.kanade.tachiyomi.source.kotatsu

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.Headers
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder

/**
 * Wraps a Kotatsu [MangaParser] as a Mihon/Yokai [CatalogueSource].
 *
 * This is a first-pass adapter. It maps the Kotatsu data model onto the
 * Mihon source model so the parser's manga can be browsed, searched and read
 * like any other source. It assumes the kotatsu-parsers library is on the
 * classpath (see the composite-build / dependency wiring).
 */
class KotatsuCatalogueSource(
    private val parser: MangaParser,
    override val id: Long = generateId(parser.source.title, parser.source.locale),
) : HttpSource() {

    private val pageMangaMap = mutableMapOf<String, org.koitharu.kotatsu.parsers.model.MangaPage>()

    // Kotatsu chapter ids keyed by manga url then chapter url, so a long series keeps
    // the ids of its oldest chapters and bulk restores do not evict each other.
    private val chapterIdMaps = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Long>>()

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

    override val name: String
        get() = parser.source.title

    override val lang: String
        get() = parser.source.locale

    override val supportsLatest: Boolean
        get() = true

    override val headers: Headers by lazy { parser.getRequestHeaders() }

    override val baseUrl: String
        get() = run {
            val domain = parser.domain.trim()
            if (domain.isBlank()) ""
            else if (domain.contains("://")) domain.trimEnd('/')
            else "https://${domain.trim('/')}"
        }

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val list = parser.getList(offset, SortOrder.POPULARITY, MangaListFilter.EMPTY)
        return MangasPage(list.map(::toSManga), list.size >= PAGE_SIZE)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val list = parser.getList(offset, SortOrder.NEWEST, MangaListFilter.EMPTY)
        return MangasPage(list.map(::toSManga), list.size >= PAGE_SIZE)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val filter = MangaListFilter(query = query.takeIf { it.isNotBlank() })
        val order = if (query.isBlank()) SortOrder.POPULARITY else SortOrder.RELEVANCE
        val list = parser.getList(offset, order, filter)
        return MangasPage(list.map(::toSManga), list.size >= PAGE_SIZE)
    }

    override suspend fun getMangaDetails(manga: SManga): SManga {
        val parsed = fetchDetailsWithFallback(manga)
        return toSManga(parsed).apply { initialized = true }
    }

    override suspend fun getChapterList(manga: SManga): List<SChapter> {
        val parsed = fetchDetailsWithFallback(manga)
        val parsedChapters = parsed.chapters.orEmpty()
        val idMap = chapterIdMaps.getOrPut(manga.url) { java.util.concurrent.ConcurrentHashMap() }
        parsedChapters.forEach { idMap[it.url] = it.id }
        co.touchlab.kermit.Logger.d { "Kotatsu chapter ids (first 5): ${idMap.entries.take(5)}" }
        val chapters = parsedChapters.map(::toSChapter)
        // Yokai expects the newest chapter first (source_order 0 = newest). Kotatsu
        // parsers may return either order, so normalise to newest-first by upload
        // date, then by chapter number. When neither is available, parsers usually
        // return oldest-first, so reverse to avoid an inverted source_order.
        val hasDates = chapters.any { it.date_upload > 0L }
        val hasNumbers = chapters.any { it.chapter_number > 0f }
        return if (!hasDates && !hasNumbers) {
            chapters.reversed()
        } else {
            chapters.sortedWith(
                compareByDescending<SChapter> { it.date_upload }
                    .thenByDescending { it.chapter_number },
            )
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
            val resolved = findMangaByTitle(manga.title)
            if (resolved != null) {
                manga.url = resolved.url.trim()
                manga.thumbnail_url = resolved.coverUrl ?: resolved.largeCoverUrl ?: manga.thumbnail_url
                parser.getDetails(resolved)
            } else {
                throw e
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
            null
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val kotatsuChapter = toMangaChapter(chapter)
        val pages = parser.getPages(kotatsuChapter)
        pages.forEach { pageMangaMap[it.url] = it }
        // Resolve image URLs lazily via getImageUrl instead of calling getPageUrl for
        // every page up front, which previously meant N network calls before reading.
        return pages.mapIndexed { index, page ->
            Page(
                index = index,
                url = page.url,
                imageUrl = null,
            )
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        val mangaPage = pageMangaMap[page.url]
        return if (mangaPage != null) parser.getPageUrl(mangaPage) else page.imageUrl ?: page.url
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
        url = manga.url
        title = manga.title
        author = manga.authors.joinToString(", ").takeIf { it.isNotBlank() }
        description = manga.description
        genre = manga.tags.map(MangaTag::title).joinToString(", ").takeIf { it.isNotBlank() }
        thumbnail_url = manga.coverUrl ?: manga.largeCoverUrl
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

    private fun toManga(manga: SManga): Manga {
        // Reconstruct a minimal Manga for parser calls. The parser identifies
        // manga by url + source, so title/id are filled with placeholders.
        return Manga(
            id = 0L,
            title = manga.title,
            altTitles = emptySet<String>(),
            url = manga.url,
            publicUrl = manga.url,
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
        name = buildString {
            append(chapter.title ?: chapter.name)
            if (chapter.volume > 0) append(" (Vol. ${chapter.volume})")
        }
        date_upload = chapter.uploadDate
        chapter_number = chapter.number
        scanlator = listOfNotNull(chapter.scanlator, chapter.branch)
            .joinToString(" / ").takeIf { it.isNotBlank() }
    }

    private fun toMangaChapter(chapter: SChapter): MangaChapter {
        return MangaChapter(
            id = 0L,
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

    companion object {
        private const val PAGE_SIZE = 30

        private fun generateId(name: String, lang: String): Long {
            val key = "${name.lowercase()}/$lang/1"
            val bytes = java.security.MessageDigest.getInstance("MD5").digest(key.toByteArray())
            return (0..7).map { bytes[it].toLong() and 0xff shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
        }
    }
}
