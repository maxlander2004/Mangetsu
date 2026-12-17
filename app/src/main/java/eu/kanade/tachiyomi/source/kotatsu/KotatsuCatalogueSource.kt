package eu.kanade.tachiyomi.source.kotatsu

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.CatalogueSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.rethrowIfCancellation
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
        Logger.e(e) { "Kotatsu source=$name method=$method url=$url" }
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
            val url = if (domain.isBlank()) {
                ""
            } else if (domain.contains("://")) {
                domain.trimEnd('/')
            } else {
                "https://${domain.trim('/')}"
            }
            if (url.startsWith("http://", ignoreCase = true)) {
                Logger.w { "Cleartext HTTP source keeps a per-host exception: $name -> $url" }
            }
            url
        }

    override fun getFilterList(): FilterList = FilterList()

    private val popularFallbackNotes = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** Returns the note shown when Popular had to fall back to another order. */
    fun popularFallbackNote(): String? = popularFallbackNotes[id]

    override suspend fun getPopularManga(page: Int): MangasPage {
        return tryDomainFallback(baseUrl) {
            val offset = (page - 1) * PAGE_SIZE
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

                var lastError: Throwable? = null
                var popularEmpty = false
                for (order in ordered) {
                    try {
                        val list = parser.getList(offset, order, MangaListFilter.EMPTY)
                        val mangas = list.map(::toSManga).filter { manga ->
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
                        if (mangas.isNotEmpty() || order == ordered.last()) {
                            if (order != SortOrder.POPULARITY && popularEmpty) {
                                popularFallbackNotes[id] = "Popular is not available for this source; showing ${order.name.lowercase()}"
                            } else if (order == SortOrder.POPULARITY) {
                                popularFallbackNotes.remove(id)
                            }
                            recordSuccess()
                            return@tryDomainFallback MangasPage(mangas, mangas.size >= PAGE_SIZE)
                        }
                    } catch (e: Throwable) {
                e.rethrowIfCancellation()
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
                e.rethrowIfCancellation()
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        return tryDomainFallback(baseUrl) {
            val offset = (page - 1) * PAGE_SIZE
            try {
                val list = parser.getList(offset, SortOrder.NEWEST, MangaListFilter.EMPTY)
                val mangas = list.map(::toSManga).filter { manga ->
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
                recordSuccess()
                MangasPage(mangas, mangas.size >= PAGE_SIZE)
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
            }
        }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        return tryDomainFallback(baseUrl) {
            val offset = (page - 1) * PAGE_SIZE
            val filter = MangaListFilter(query = query.takeIf { it.isNotBlank() })
            val order = if (query.isBlank()) SortOrder.POPULARITY else SortOrder.RELEVANCE
            try {
                val list = parser.getList(offset, order, filter)
                val mangas = list.map(::toSManga).filter { manga ->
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
                recordSuccess()
                MangasPage(mangas, mangas.size >= PAGE_SIZE)
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
                recordError("getList", baseUrl, e)
                throw Exception(if (isHttp404(e)) "HTTP 404 on $baseUrl. The site may have moved or the parser is out of date" else e.toReadableMessage(), e)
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
                e.rethrowIfCancellation()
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
                e.rethrowIfCancellation()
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
                e.rethrowIfCancellation()
            val resolved = findMangaByTitle(manga.title)
            if (resolved != null) {
                manga.url = resolved.url.trim()
                manga.thumbnail_url = resolved.coverUrl?.takeIf { it.isNotBlank() } ?: resolved.largeCoverUrl?.takeIf { it.isNotBlank() } ?: manga.thumbnail_url
                try {
                    parser.getDetails(resolved)
                } catch (e2: Throwable) {
                    e2.rethrowIfCancellation()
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
                e.rethrowIfCancellation()
            null
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return try {
            val kotatsuChapter = toMangaChapter(chapter)
            val pages = parser.getPages(kotatsuChapter)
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
                e.rethrowIfCancellation()
            recordError("getPages", chapter.url, e)
            throw Exception(e.toReadableMessage(), e)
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
                e.rethrowIfCancellation()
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
        // Inject any clearance cookies held by Yokai's shared CookieJar so Cloudflare
        // cleared sessions carry over to cover image requests.
        runCatching {
            val cookies = network.cookieJar.loadForRequest(resolved.toHttpUrl())
            if (cookies.isNotEmpty()) {
                builder.set("Cookie", cookies.joinToString("; ") { "${it.name}=${it.value}" })
            }
        }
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
        runCatching {
            val cookies = network.cookieJar.loadForRequest(url.toHttpUrl())
            if (cookies.isNotEmpty()) {
                builder.set("Cookie", cookies.joinToString("; ") { "${it.name}=${it.value}" })
            }
        }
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
                e.rethrowIfCancellation()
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
                e.rethrowIfCancellation()
            if (!isHttp404(e) || presets.size <= 1) throw e
        }
        // Try each alternate domain.
        for (candidate in presets) {
            if (candidate == original) continue
            setDomainPref(candidate)
            try {
                return action()
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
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

        /** Resolves a possibly relative cover URL against the source base URL. */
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
