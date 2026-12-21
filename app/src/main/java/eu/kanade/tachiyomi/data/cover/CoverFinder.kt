package eu.kanade.tachiyomi.data.cover

import co.touchlab.kermit.Logger

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.domain.manga.models.Manga
import yokai.domain.manga.models.MangaUpdate
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runInterruptible
import yokai.data.DatabaseHandler
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.UpdateManga

/**
 * Finds a real cover for a title in this order:
 * 1. its own source with the stored cover URL,
 * 2. fresh details from the same source,
 * 3. other enabled sources,
 * 4. public databases (AniList, MangaDex, Kitsu, Jikan).
 */
class CoverFinder(
    private val coverCache: CoverCache,
    private val network: NetworkHelper,
    private val sourceManager: SourceManager,
    private val updateManga: UpdateManga,
    private val getChapter: GetChapter,
    private val getLibraryManga: GetLibraryManga,
    handler: DatabaseHandler,
) {
    val imageFetcher = CoverImageFetcher(coverCache, network)
    private val lookupStore = CoverLookupStore(handler)
    private val publicLookup = PublicCoverLookup(network, lookupStore)
    private val aniListBatcher = AniListBatcher(publicLookup)

    sealed class Outcome {
        data class Found(val candidate: CoverCandidate, val replacedExisting: Boolean) : Outcome()
        data class NotFound(val previousCoverKept: Boolean) : Outcome()
        data class TimedOut(val previousCoverKept: Boolean = false) : Outcome()
        data class Skipped(val reason: String) : Outcome()
    }

    data class Result(
        val mangaId: Long?,
        val title: String,
        val outcome: Outcome,
        val step: CoverStep? = null,
    )

    fun hasCustomCover(manga: Manga): Boolean = coverCache.getCustomCoverFile(manga).exists()

    fun hasValidCover(manga: Manga): Boolean = imageFetcher.isExistingCoverValid(manga)

    /** Finds one cover and saves it unless [apply] is false. Never overwrites a custom cover. */
    suspend fun find(
        manga: Manga,
        apply: Boolean = true,
        userChosen: Boolean = false,
    ): Result {
        if (!userChosen && (hasCustomCover(manga) || manga.cover_origin == CoverOrigins.CUSTOM)) {
            return Result(manga.id, manga.title, Outcome.Skipped("custom cover"))
        }
        val currentValid = hasValidCover(manga)
        val hasExisting = !manga.thumbnail_url.isNullOrBlank()
        val source = sourceManager.get(manga.source) as? HttpSource
        val isLongSeries = runCatching { getChapter.awaitAll(manga, true).size > 1 }.getOrDefault(false)
        val query = PublicCoverLookup.LookupQuery(
            title = manga.title,
            altTitles = altTitleList(manga),
            author = manga.author,
            isLongSeries = isLongSeries,
        )

        val startedAt = System.currentTimeMillis()
        val TITLE_BUDGET_MS = 12_000L
        // Step 1: stored cover URL from the title's own source.
        val origin = manga.cover_origin
        val borrowed = origin != null && origin != CoverOrigins.SOURCE
        if (!borrowed && !manga.thumbnail_url.isNullOrBlank()) {
            val url = manga.thumbnail_url!!
            val loaded = imageFetcher.fetchFromSource(source, url).loaded
            if (loaded != null) {
                val candidate = CoverCandidate(loaded.url, source?.name ?: "source", CoverOrigins.SOURCE, manga.title, 1.0, CoverStep.OWN_SOURCE)
                if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                    return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = false), CoverStep.OWN_SOURCE)
                }
                if (!apply) return Result(manga.id, manga.title, Outcome.Found(candidate, false), CoverStep.OWN_SOURCE)
            }
        }

        // Step 2: fresh details from the same source (CDN URLs move).
        if (source != null) {
            val freshUrl = withTimeoutOrNull(DETAILS_TIMEOUT_MS) {
                runCatching {
                    source.getMangaUpdate(
                        manga = manga.copy(),
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = false,
                    ).manga.thumbnail_url
                }.getOrNull()
            }
            if (!freshUrl.isNullOrBlank()) {
                val loaded = imageFetcher.fetchFromSource(source, freshUrl).loaded
                if (loaded != null) {
                    val candidate = CoverCandidate(
                        url = loaded.url,
                        sourceName = source.name,
                        origin = CoverOrigins.SOURCE,
                        matchedTitle = manga.title,
                        score = 1.0,
                        step = CoverStep.FRESH_DETAILS,
                    )
                    if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                        return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = currentValid), CoverStep.FRESH_DETAILS)
                    }
                    if (!apply && CoverWriteRules.canWrite(hasCustomCover(manga), origin, currentValid, candidate.origin)) {
                        return Result(manga.id, manga.title, Outcome.Found(candidate, currentValid), CoverStep.FRESH_DETAILS)
                    }
                }
            }
        }

        if (System.currentTimeMillis() - startedAt > TITLE_BUDGET_MS) {
            return Result(manga.id, manga.title, Outcome.TimedOut(previousCoverKept = hasExisting && currentValid))
        }
        // Step 3: public databases FIRST for titles without a usable own-source cover.
        // Tiny JSON, then one image. Stop at the first good image. AniList is asked in one
        // batch request, so parallel searches of many titles share it.
        val dbCandidates = databaseCandidates(query)
        for (candidate in dbCandidates.sortedByDescending { it.score }) {
            val loaded = imageFetcher.fetchExternal(candidate.url).loaded ?: continue
            if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = currentValid), CoverStep.DATABASE)
            }
            if (!apply && CoverWriteRules.canWrite(hasCustomCover(manga), origin, currentValid, candidate.origin)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, currentValid), CoverStep.DATABASE)
            }
        }

        if (System.currentTimeMillis() - startedAt > TITLE_BUDGET_MS) {
            return Result(manga.id, manga.title, Outcome.TimedOut(previousCoverKept = hasExisting && currentValid))
        }
        // Step 4: other enabled sources LAST. Rank candidates, download only the best;
        // try the next best if it fails validation (max 2 downloads).
        val otherCandidates = otherSourceCandidates(manga, source)
            .sortedWith(compareByDescending<CoverCandidate> { it.score }.thenBy { it.sourceName })
        var downloads = 0
        for (candidate in otherCandidates) {
            if (downloads >= 2) break
            val otherSource = runCatching {
                sourceManager.get(sourceIdForName(candidate.sourceName)) as? HttpSource
            }.getOrNull()
            val loaded = imageFetcher.fetchFromSource(otherSource, candidate.url).loaded
            downloads++
            if (loaded == null) continue
            if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = currentValid), CoverStep.OTHER_SOURCE)
            }
            if (!apply && CoverWriteRules.canWrite(hasCustomCover(manga), origin, currentValid, candidate.origin)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, currentValid), CoverStep.OTHER_SOURCE)
            }
        }

        return Result(manga.id, manga.title, Outcome.NotFound(previousCoverKept = hasExisting && currentValid))
    }

    enum class ManualSourceKind { SOURCE, DATABASE }

    /** One searchable place: an enabled app source or a public database. */
    data class ManualSource(
        val key: String,
        val name: String,
        val kind: ManualSourceKind,
    )

    /** One source answer on the manual screen. */
    data class ManualSearchEvent(
        val source: ManualSource,
        val candidates: List<CoverCandidate>,
        val status: String,
        val failed: Boolean = false,
    )

    /** Every source the user can search by hand: enabled sources plus four databases. */
    fun manualSources(): List<ManualSource> {
        val sources = sourceManager.getCatalogueSources()
            .filterIsInstance<HttpSource>()
            .map { ManualSource("source:${it.id}", it.name, ManualSourceKind.SOURCE) }
        val databases = DATABASE_KEYS.map { key ->
            ManualSource("db:$key", databaseLabel(key), ManualSourceKind.DATABASE)
        }
        return sources + databases
    }

    fun databaseKeys(): List<String> = DATABASE_KEYS

    /** Number of enabled app sources a manual or bulk search can use. */
    fun otherSourceCount(): Int = sourceManager.getCatalogueSources().count { it is HttpSource }

    fun databaseLabel(key: String): String = when (key) {
        "anilist" -> "AniList"
        "mangadex" -> "MangaDex"
        "kitsu" -> "Kitsu"
        "jikan" -> "MyAnimeList"
        else -> key
    }

    /**
     * Manual search: streams one [ManualSearchEvent] per selected source as answers arrive.
     * Weak matches are kept, nothing is filtered by the automatic rules, and a slow source
     * does not block the others.
     */
    fun manualSearch(
        manga: Manga,
        query: String,
        selected: Set<String>,
    ): Flow<ManualSearchEvent> = channelFlow {
        val cleanQuery = CoverSearchQueries.effectiveQuery(query, manga.title)
        val sources = CoverSearchQueries.selectedSources(manualSources(), selected) { it.key }
        val isLongSeries = runCatching { getChapter.awaitAll(manga, true).size > 1 }.getOrDefault(false)
        val dbQuery = PublicCoverLookup.LookupQuery(
            title = cleanQuery,
            altTitles = altTitleList(manga),
            author = manga.author,
            isLongSeries = isLongSeries,
            threshold = CoverMatchBadge.MANUAL_THRESHOLD,
            limit = 12,
        )
        val semaphore = Semaphore(3)
        // Keep the channel open until every source has answered or timed out.
        coroutineScope {
            sources.forEach { source ->
                launch(Dispatchers.IO) {
                    val outcome = semaphore.withPermit { runCatchingSearch(source, manga, cleanQuery, dbQuery) }
                    if (outcome != null) send(outcome)
                }
            }
        }
    }

    private suspend fun runCatchingSearch(
        source: ManualSource,
        manga: Manga,
        query: String,
        dbQuery: PublicCoverLookup.LookupQuery,
    ): ManualSearchEvent? {
        return try {
            val candidates = withTimeoutOrNull(MANUAL_TIMEOUT_MS) {
                when (source.kind) {
                    ManualSourceKind.DATABASE -> publicLookup.searchDatabase(source.key.removePrefix("db:"), dbQuery)
                    ManualSourceKind.SOURCE -> {
                        val catalogue = sourceManager.getCatalogueSources()
                            .firstOrNull { "source:${it.id}" == source.key }
                        if (catalogue == null) emptyList() else searchOneSource(catalogue, manga, query)
                    }
                }
            }
            if (candidates == null) {
                ManualSearchEvent(source, emptyList(), "timed out", failed = true)
            } else {
                val cleaned = candidates
                    .filter { it.url.isNotBlank() }
                    .distinctBy { it.url }
                    .sortedWith(compareByDescending<CoverCandidate> { it.score }.thenBy { it.sourceName })
                    .take(MANUAL_LIMIT_PER_SOURCE)
                val status = if (cleaned.isEmpty()) "no results" else "${cleaned.size} results"
                ManualSearchEvent(source, cleaned, status)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ManualSearchEvent(source, emptyList(), "error: ${e.message ?: e.javaClass.simpleName}", failed = true)
        }
    }

    /** Search one app source by hand and keep every result with a cover, weak matches included. */
    private suspend fun searchOneSource(
        source: CatalogueSource,
        manga: Manga,
        query: String,
    ): List<CoverCandidate> {
        val results = runCatching { source.getSearchManga(1, query, FilterList()).mangas }.getOrNull()
            ?: return emptyList()
        val expected = listOf(query) + altTitleList(manga) + manga.title
        return results.mapNotNull { item ->
            val rawUrl = item.thumbnail_url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val resolved = when (source) {
                is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, rawUrl)
                else -> rawUrl
            }
            val score = CoverMatching.match(
                candidateTitles = listOf(item.title),
                expectedTitles = expected,
                candidateAuthor = item.author,
                expectedAuthor = manga.author,
                threshold = CoverMatchBadge.MANUAL_THRESHOLD,
            )?.score ?: CoverMatching.similarity(item.title, query)
            CoverCandidate(
                url = resolved,
                sourceName = source.name,
                origin = CoverOrigins.otherSource(source.name),
                matchedTitle = item.title,
                score = score,
                step = CoverStep.OTHER_SOURCE,
                sourceId = source.id,
            )
        }
    }

    /**
     * Relaxed candidates for the bulk run: all other enabled sources and the databases,
     * up to three query variants, a lower similarity threshold and up to three covers each.
     */
    suspend fun relaxedCandidates(manga: Manga): List<CoverCandidate> {
        val sources = sourceManager.getCatalogueSources()
            .filter { it.id != manga.source && it is HttpSource }
        val queries = CoverSearchQueries.variants(manga.title, altTitleList(manga), 3)
        val isLongSeries = runCatching { getChapter.awaitAll(manga, true).size > 1 }.getOrDefault(false)
        val semaphore = Semaphore(3)
        val found = mutableListOf<CoverCandidate>()
        coroutineScope {
            sources.map { source ->
                async {
                    semaphore.withPermit {
                        val perSource = mutableListOf<CoverCandidate>()
                        for (query in queries) {
                            val results = withTimeoutOrNull(RELAXED_TIMEOUT_MS) {
                                runCatching { source.getSearchManga(1, query, FilterList()).mangas }.getOrNull()
                            } ?: continue
                            for (item in results) {
                                val rawUrl = item.thumbnail_url?.takeIf { it.isNotBlank() } ?: continue
                                val match = CoverMatching.match(
                                    candidateTitles = listOf(item.title),
                                    expectedTitles = listOf(manga.title) + altTitleList(manga),
                                    candidateAuthor = item.author,
                                    expectedAuthor = manga.author,
                                    threshold = RELAXED_THRESHOLD,
                                ) ?: continue
                                val resolved = when (source) {
                                    is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, rawUrl)
                                    else -> rawUrl
                                }
                                perSource += CoverCandidate(
                                    url = resolved,
                                    sourceName = source.name,
                                    origin = CoverOrigins.otherSource(source.name),
                                    matchedTitle = item.title,
                                    score = match.score,
                                    step = CoverStep.OTHER_SOURCE,
                                    sourceId = source.id,
                                )
                            }
                        }
                        perSource
                    }
                }
            }.awaitAll().forEach { found += it }
        }
        val dbQuery = PublicCoverLookup.LookupQuery(
            title = queries.firstOrNull() ?: manga.title,
            altTitles = altTitleList(manga),
            author = manga.author,
            isLongSeries = isLongSeries,
            threshold = RELAXED_THRESHOLD,
            limit = 5,
        )
        found += withTimeoutOrNull(RELAXED_TIMEOUT_MS * 2) {
            publicLookup.lookupAll(dbQuery)
        }.orEmpty()
        // Never propose the cover the title already has.
        return found
            .filter { it.url != manga.thumbnail_url && it.url.isNotBlank() }
            .distinctBy { it.url }
            .sortedByDescending { it.score }
            .take(RELAXED_MAX_CANDIDATES)
    }

    /** Top candidates from steps 3 and 4 for the "Find another cover" picker. */
    suspend fun findCandidates(manga: Manga, limit: Int = 6): List<CoverCandidate> {
        val source = sourceManager.get(manga.source) as? HttpSource
        val isLongSeries = runCatching { getChapter.awaitAll(manga, true).size > 1 }.getOrDefault(false)
        val query = PublicCoverLookup.LookupQuery(manga.title, altTitleList(manga), manga.author, isLongSeries)
        val result = mutableListOf<CoverCandidate>()
        result += otherSourceCandidates(manga, source)
        result += publicLookup.lookupAll(query)
        return result.distinctBy { it.url }.take(limit)
    }

    /**
     * Saves a cover the user picked by hand. It becomes the permanent custom cover, so it
     * works offline and no automatic search ever replaces it.
     */
    suspend fun applyChosen(manga: Manga, candidate: CoverCandidate): CoverApplyResult {
        val outcome = fetchCandidate(manga, candidate)
        val loaded = outcome.loaded ?: return CoverApplyResult.Failed(outcome.failure ?: CoverApplyFailure.NETWORK)
        val ok = saveUserChosen(manga, loaded, candidate.url, candidate.score)
        return if (ok) CoverApplyResult.Saved else CoverApplyResult.Failed(CoverApplyFailure.WRITE_FAILED)
    }

    /** Tries up to [max] candidates for a title, returning the result of the first success. */
    suspend fun applyChosenAny(manga: Manga, candidates: List<CoverCandidate>, max: Int = 3): CoverApplyResult {
        var last: CoverApplyResult = CoverApplyResult.Failed(CoverApplyFailure.NETWORK)
        for (c in candidates.take(max)) {
            val r = applyChosen(manga, c)
            if (r is CoverApplyResult.Saved) return r
            last = r
        }
        return last
    }

    /** Applies an exact-match candidate from the bulk run, with the normal write rules. */
    suspend fun applyAuto(manga: Manga, candidate: CoverCandidate): Boolean {
        val loaded = fetchCandidate(manga, candidate).loaded ?: return false
        if (hasCustomCover(manga) || manga.cover_origin == CoverOrigins.CUSTOM) return false
        return applyCandidate(manga, candidate, loaded, currentValid = hasValidCover(manga), userChosen = false)
    }

    private suspend fun fetchCandidate(manga: Manga, candidate: CoverCandidate): CoverImageFetcher.FetchOutcome = when {
        candidate.origin == CoverOrigins.SOURCE -> {
            val source = sourceManager.get(manga.source) as? HttpSource
            imageFetcher.fetchFromSource(source, candidate.url)
        }
        candidate.origin.startsWith("other_source:") -> {
            val otherSource = if (candidate.sourceId != null) {
                sourceManager.get(candidate.sourceId) as? HttpSource
            } else {
                val name = candidate.origin.removePrefix("other_source:")
                sourceManager.getCatalogueSources()
                    .firstOrNull { it.name == name && it is HttpSource } as? HttpSource
            }
            if (otherSource == null) {
                CoverImageFetcher.FetchOutcome(null, CoverApplyFailure.SOURCE_NOT_FOUND, "source not found")
            } else {
                imageFetcher.fetchFromSource(otherSource, candidate.url)
            }
        }
        else -> imageFetcher.fetchExternal(candidate.url)
    }

    /** Pasted image link: downloads, validates and saves it as the user's cover. */
    suspend fun applyChosenUrl(manga: Manga, url: String): CoverApplyResult {
        val clean = url.trim()
        if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) {
            return CoverApplyResult.Failed(CoverApplyFailure.NOT_IMAGE)
        }
        val outcome = imageFetcher.fetchExternal(clean)
        val loaded = outcome.loaded ?: return CoverApplyResult.Failed(outcome.failure ?: CoverApplyFailure.NETWORK)
        val ok = saveUserChosen(manga, loaded, clean, 1.0)
        return if (ok) CoverApplyResult.Saved else CoverApplyResult.Failed(CoverApplyFailure.WRITE_FAILED)
    }

    /** Saves downloaded bytes as the permanent custom cover and updates the database row. */
    private suspend fun saveUserChosen(
        manga: Manga,
        loaded: CoverImageFetcher.Loaded,
        url: String,
        score: Double,
    ): Boolean {
        val id = manga.id ?: return false
        // Write the new file first; the cache replaces the old file only after the new
        // image is decoded and written, so a failure never removes a working cover.
        runCatching { coverCache.setCustomCoverToCache(manga, loaded.bytes) }.getOrElse { return false }
        val file = coverCache.getCustomCoverFile(manga)
        if (!file.exists() || file.length() == 0L) return false
        manga.thumbnail_url = url
        manga.cover_origin = CoverOrigins.CUSTOM
        manga.cover_score = score
        manga.cover_last_modified = System.currentTimeMillis()
        updateManga.await(
            MangaUpdate(
                id = id,
                thumbnailUrl = url,
                coverLastModified = manga.cover_last_modified,
                coverOrigin = CoverOrigins.CUSTOM,
                coverScore = score,
            ),
        )
        runCatching { lookupStore.clearRetry(id) }
        runCatching { eu.kanade.tachiyomi.data.library.LibraryUpdateJob.updateMutableFlow.tryEmit(id) }
        return true
    }

    private suspend fun applyCandidate(
        manga: Manga,
        candidate: CoverCandidate,
        loaded: CoverImageFetcher.Loaded,
        currentValid: Boolean,
        userChosen: Boolean,
    ): Boolean {
        val currentOrigin = manga.cover_origin
        if (!userChosen && !CoverWriteRules.canWrite(hasCustomCover(manga), currentOrigin, currentValid, candidate.origin)) {
            return false
        }
        if (userChosen && hasCustomCover(manga)) coverCache.deleteCustomCover(manga)
        co.touchlab.kermit.Logger.i { "CoverFinder.applyCandidate loaded.url=${loaded.url} candidate.url=${candidate.url} identical=${loaded.url == candidate.url}" }
        // Save under the key that will be read (candidate.url == future thumbnail_url).
        // If the fetched URL differs, also save under the fetched key as a safety net.
        val saved = imageFetcher.save(loaded, candidate.url) ?: return false
        if (loaded.url != candidate.url) {
            runCatching { imageFetcher.save(loaded, loaded.url) }
            co.touchlab.kermit.Logger.w { "CoverFinder.applyCandidate URL mismatch: saved under both ${candidate.url} and ${loaded.url}" }
        }
        if (!saved.exists()) return false
        manga.thumbnail_url = candidate.url
        manga.cover_origin = candidate.origin
        manga.cover_score = candidate.score
        manga.cover_last_modified = System.currentTimeMillis()
        val id = manga.id ?: return true
        updateManga.await(
            MangaUpdate(
                id = id,
                thumbnailUrl = candidate.url,
                coverLastModified = manga.cover_last_modified,
                coverOrigin = candidate.origin,
                coverScore = candidate.score,
            ),
        )
        if (id > 0) {
            runCatching { lookupStore.clearRetry(id) }
            runCatching { eu.kanade.tachiyomi.data.library.LibraryUpdateJob.updateMutableFlow.tryEmit(id) }
        }
        return true
    }

    private fun altTitleList(manga: Manga): List<String> =
        manga.alt_title?.split(";", "|", ",")?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()

    private suspend fun otherSourceCandidates(manga: Manga, ownSource: HttpSource?): List<CoverCandidate> {
        val enabled = sourceManager.getCatalogueSources()
            .filter { it.id != manga.source && it is HttpSource }
            .filter { source -> !eu.kanade.tachiyomi.network.CloudflareHostBreaker.isPaused(source.name) }
        if (enabled.isEmpty()) return emptyList()
        val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
        val usage = library.groupingBy { it.manga.source }.eachCount()
        // Rank by recent success rate (stored per source) then library usage. Use usage as proxy.
        val sources = enabled
            .sortedWith(compareByDescending<eu.kanade.tachiyomi.source.CatalogueSource> { usage[it.id] ?: 0 })
            .take(MAX_OTHER_SOURCES)

        val candidates = coroutineScope {
            sources.map { source ->
                async(Dispatchers.IO) {
                    findOnOtherSource(manga, source)
                }
            }.awaitAll().filterNotNull()
        }
        return candidates.sortedWith(compareByDescending<CoverCandidate> { it.score }.thenBy { it.sourceName })
    }

    private suspend fun findOnOtherSource(
        manga: Manga,
        source: CatalogueSource,
    ): CoverCandidate? {
        val expected = listOf(manga.title) + altTitleList(manga)
        // One query first (normalized primary title); try alternates only if zero results.
        val queries = listOf(manga.title) + altTitleList(manga)
        for (query in queries) {
            val results = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                eu.kanade.tachiyomi.network.NoSolve.run {
                    runCatching { source.getSearchManga(1, query, FilterList()).mangas }.getOrNull()
                }
            }
            if (results == null) {
                // timeout or error: record failure for circuit breaker
                eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordFailure(source.name)
                return null
            }
            var found: CoverCandidate? = null
            for (item in results) {
                val match = CoverMatching.match(
                    candidateTitles = listOf(item.title),
                    expectedTitles = expected,
                    candidateAuthor = item.author,
                    expectedAuthor = manga.author,
                ) ?: continue
                val rawUrl = item.thumbnail_url?.takeIf { it.isNotBlank() } ?: continue
                val resolved = when (source) {
                    is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, rawUrl)
                    else -> rawUrl
                }
                found = CoverCandidate(
                    url = resolved,
                    sourceName = source.name,
                    origin = CoverOrigins.otherSource(source.name),
                    matchedTitle = item.title,
                    score = match.score,
                    step = CoverStep.OTHER_SOURCE,
                    sourceId = source.id,
                )
                break
            }
            if (found != null) {
                eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordSuccess(source.name)
                return found
            }
            // zero results for this query: try next alternate
        }
        eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordFailure(source.name)
        return null
    }

    private fun sourceIdForName(name: String): Long =
        runCatching { sourceManager.getCatalogueSources().firstOrNull { it.name == name }?.id }.getOrNull() ?: -1L

    suspend fun scheduleRetry(mangaId: Long) {
        val attempts = lookupStore.getRetry(mangaId)?.attempts ?: 0
        if (attempts >= CoverLookupStore.RETRY_DELAYS_MS.size) {
            lookupStore.clearRetry(mangaId)
            return
        }
        lookupStore.setRetry(mangaId, attempts + 1, CoverLookupStore.nextRetryAt(attempts, System.currentTimeMillis()))
    }

    suspend fun clearRetry(mangaId: Long) {
        lookupStore.clearRetry(mangaId)
    }

    /**
     * Database candidates for one title. AniList comes from the shared batch request; the
     * other databases run one by one. Results are filtered by the query threshold.
     */
    private suspend fun databaseCandidates(query: PublicCoverLookup.LookupQuery): List<CoverCandidate> {
        val titles = listOf(query.title) + query.altTitles
        val aniList = aniListBatcher.lookup(titles).values.flatten()
        val others = runCatching { publicLookup.lookupOtherDatabases(query) }.getOrDefault(emptyList())
        return (aniList + others)
            .filter { it.url.isNotBlank() && it.score >= query.threshold }
            .distinctBy { it.url }
            .sortedByDescending { it.score }
    }

    /** One cheap public-database candidate for the refresh re-check (at most one lookup). */
    suspend fun cheapPublicCover(manga: Manga): CoverCandidate? {
        val isLongSeries = runCatching { getChapter.awaitAll(manga, true).size > 1 }.getOrDefault(false)
        val query = PublicCoverLookup.LookupQuery(
            title = manga.title,
            altTitles = altTitleList(manga),
            author = manga.author,
            isLongSeries = isLongSeries,
            limit = 1,
        )
        return runCatching { databaseCandidates(query).firstOrNull() }.getOrNull()
    }

    suspend fun dueRetries(now: Long = System.currentTimeMillis()): List<CoverLookupStore.Retry> =
        lookupStore.dueRetries(now)

    companion object {
        private const val MAX_OTHER_SOURCES = 4
        private const val SEARCH_TIMEOUT_MS = 4_000L
        private const val DETAILS_TIMEOUT_MS = 10_000L
        private const val MANUAL_TIMEOUT_MS = 12_000L
        private const val MANUAL_LIMIT_PER_SOURCE = 12
        private const val RELAXED_TIMEOUT_MS = 12_000L
        private const val RELAXED_THRESHOLD = 0.72
        private const val RELAXED_MAX_CANDIDATES = 6
        private val DATABASE_KEYS = listOf("anilist", "mangadex", "kitsu", "jikan")
    }
}
