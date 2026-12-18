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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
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

    sealed class Outcome {
        data class Found(val candidate: CoverCandidate, val replacedExisting: Boolean) : Outcome()
        data class NotFound(val previousCoverKept: Boolean) : Outcome()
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

        // Step 1: stored cover URL from the title's own source.
        val origin = manga.cover_origin
        val borrowed = origin != null && origin != CoverOrigins.SOURCE
        if (!borrowed && !manga.thumbnail_url.isNullOrBlank()) {
            val url = manga.thumbnail_url!!
            val loaded = imageFetcher.fetchFromSource(source, url)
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
                val loaded = imageFetcher.fetchFromSource(source, freshUrl)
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

        // Step 3: same title in other enabled sources. Pick the largest valid cover.
        val otherCandidates = otherSourceCandidates(manga, source)
        if (otherCandidates.isNotEmpty()) {
            val loadedList = coroutineScope {
                otherCandidates.map { candidate ->
                    async {
                        val otherSource = runCatching {
                            sourceManager.get(sourceIdForName(candidate.sourceName)) as? HttpSource
                        }.getOrNull()
                        candidate to imageFetcher.fetchFromSource(otherSource, candidate.url)
                    }
                }.awaitAll()
            }.filter { it.second != null }
            val largest = loadedList.maxByOrNull { it.second!!.width.toLong() * it.second!!.height }
            if (largest != null) {
                val candidate = largest.first
                val loaded = largest.second!!
                if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                    return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = currentValid), CoverStep.OTHER_SOURCE)
                }
                if (!apply && CoverWriteRules.canWrite(hasCustomCover(manga), origin, currentValid, candidate.origin)) {
                    return Result(manga.id, manga.title, Outcome.Found(candidate, currentValid), CoverStep.OTHER_SOURCE)
                }
            }
        }

        // Step 4: public databases in order. Stop at the first good image.
        val dbCandidates = publicLookup.lookupAll(query)
        for (candidate in dbCandidates) {
            val loaded = imageFetcher.fetchExternal(candidate.url) ?: continue
            if (apply && applyCandidate(manga, candidate, loaded, currentValid, userChosen)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, replacedExisting = currentValid), CoverStep.DATABASE)
            }
            if (!apply && CoverWriteRules.canWrite(hasCustomCover(manga), origin, currentValid, candidate.origin)) {
                return Result(manga.id, manga.title, Outcome.Found(candidate, currentValid), CoverStep.DATABASE)
            }
        }

        return Result(manga.id, manga.title, Outcome.NotFound(previousCoverKept = hasExisting && currentValid))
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

    /** Applies a candidate the user picked. This is allowed to replace the current cover. */
    suspend fun applyChosen(manga: Manga, candidate: CoverCandidate): Boolean {
        val loaded = when (candidate.origin) {
            CoverOrigins.SOURCE -> {
                val source = sourceManager.get(manga.source) as? HttpSource
                imageFetcher.fetchFromSource(source, candidate.url)
            }
            else -> if (candidate.origin.startsWith("other_source:")) {
                val otherSource = otherSourceCandidates(manga, sourceManager.get(manga.source) as? HttpSource)
                    .firstOrNull { it.url == candidate.url }
                    ?.let { candidateSource ->
                        runCatching {
                            sourceManager.get(sourceIdForName(candidateSource.sourceName)) as? HttpSource
                        }.getOrNull()
                    }
                imageFetcher.fetchFromSource(otherSource, candidate.url)
            } else {
                imageFetcher.fetchExternal(candidate.url)
            }
        } ?: return false
        if (hasCustomCover(manga)) coverCache.deleteCustomCover(manga)
        return applyCandidate(manga, candidate, loaded, currentValid = true, userChosen = true)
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
        if (enabled.isEmpty()) return emptyList()
        val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
        val usage = library.groupingBy { it.manga.source }.eachCount()
        val sources = enabled
            .sortedByDescending { usage[it.id] ?: 0 }
            .take(MAX_OTHER_SOURCES)

        val queries = listOf(manga.title) + altTitleList(manga)
        val semaphore = Semaphore(2)
        val candidates = coroutineScope {
            sources.map { source ->
                async {
                    semaphore.withPermit {
                        findOnOtherSource(manga, source, queries)
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return candidates.sortedWith(compareByDescending<CoverCandidate> { it.score }.thenBy { it.sourceName })
    }

    private suspend fun findOnOtherSource(
        manga: Manga,
        source: CatalogueSource,
        queries: List<String>,
    ): CoverCandidate? {
        for (query in queries.take(3)) {
            val results = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                runCatching { source.getSearchManga(1, query, FilterList()).mangas }.getOrNull()
            } ?: continue
            for (item in results) {
                val match = CoverMatching.match(
                    candidateTitles = listOf(item.title),
                    expectedTitles = listOf(manga.title) + altTitleList(manga),
                    candidateAuthor = item.author,
                    expectedAuthor = manga.author,
                ) ?: continue
                val rawUrl = item.thumbnail_url?.takeIf { it.isNotBlank() } ?: continue
                val resolved = when (source) {
                    is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, rawUrl)
                    else -> rawUrl
                }
                return CoverCandidate(
                    url = resolved,
                    sourceName = source.name,
                    origin = CoverOrigins.otherSource(source.name),
                    matchedTitle = item.title,
                    score = match.score,
                    step = CoverStep.OTHER_SOURCE,
                )
            }
        }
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

    suspend fun dueRetries(now: Long = System.currentTimeMillis()): List<CoverLookupStore.Retry> =
        lookupStore.dueRetries(now)

    companion object {
        private const val MAX_OTHER_SOURCES = 8
        private const val SEARCH_TIMEOUT_MS = 6_000L
        private const val DETAILS_TIMEOUT_MS = 10_000L
    }
}
