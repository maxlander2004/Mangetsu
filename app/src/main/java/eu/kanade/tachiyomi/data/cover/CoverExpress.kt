package eu.kanade.tachiyomi.data.cover

import android.content.Context
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.HostRequestGate
import eu.kanade.tachiyomi.network.NoSolve
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class CoverExpress(
    private val context: Context,
    private val coverFinder: CoverFinder,
    private val coverCache: CoverCache,
    private val sourceManager: SourceManager,
    private val updateManga: UpdateManga,
    private val coverTitleStateStore: CoverTitleStateStore,
    private val budget: CoverDataBudget = CoverDataBudget(),
    private val hostGate: HostRequestGate = HostRequestGate(),
    private val parallelism: Int = 4,
    private val enabled: () -> Boolean = { true },
) {

    data class Result(val own: Int, val other: Int, val missing: Int, val filled: Int, val total: Int, val ms: Long)

    private val brokenSources = ConcurrentHashMap.newKeySet<String>()
    private val consecutiveFailures = ConcurrentHashMap<String, AtomicInteger>()

    suspend fun run(
        blank: List<Manga>,
        scope: CoroutineScope,
        onProgress: ((filled: Int, total: Int) -> Unit)? = null,
    ): Result {
        val startedAt = System.currentTimeMillis()
        val capped = blank.take(CoverTitleStateRules.REFRESH_CAP)
        val ownCount = AtomicInteger(0)
        val otherCount = AtomicInteger(0)
        val filledCount = AtomicInteger(0)
        val total = capped.size
        if (!enabled() || capped.isEmpty()) {
            return Result(0, 0, total, 0, total, 0L)
        }
        val sem = Semaphore(parallelism)
        val jobs = capped.map { manga ->
            scope.launch(Dispatchers.IO) {
                sem.withPermit {
                    if (budget.exceeded) return@withPermit
                    val res = fillOne(manga)
                    if (res == FillResult.OWN) { ownCount.incrementAndGet(); filledCount.incrementAndGet() }
                    else if (res == FillResult.OTHER) { otherCount.incrementAndGet(); filledCount.incrementAndGet() }
                    onProgress?.invoke(filledCount.get(), total)
                }
            }
        }
        jobs.forEach { it.join() }
        val missing = total - filledCount.get()
        val ms = System.currentTimeMillis() - startedAt
        Logger.i { "CoverExpress done: total=$total filled=${filledCount.get()} own=${ownCount.get()} other=${otherCount.get()} missing=$missing ms=$ms" }
        return Result(ownCount.get(), otherCount.get(), missing, filledCount.get(), total, ms)
    }

    private enum class FillResult { OWN, OTHER, NONE, SKIPPED }

    private suspend fun fillOne(manga: Manga): FillResult {
        val id = manga.id ?: return FillResult.NONE
        val borrowed = manga.cover_origin != null &&
            manga.cover_origin != CoverOrigins.SOURCE &&
            manga.cover_origin != CoverOrigins.CUSTOM
        // A title that already has a valid cover is never fetched again, unless its
        // cover is borrowed from another source (then only the own source is retried).
        if (!borrowed && coverFinder.hasValidCover(manga)) return FillResult.SKIPPED
        val source = sourceManager.get(manga.source) as? HttpSource
        val sourceName = source?.name ?: ""
        val titleStart = System.currentTimeMillis()
        var stepMs = mutableMapOf<String, Long>()
        var found: String? = null
        var step = ""

        // Step A: own source cover (up to 3s)
        if (source != null && sourceName !in brokenSources) {
            val aStart = System.currentTimeMillis()
            val url = manga.thumbnail_url?.takeIf { it.isNotBlank() }
                ?: runCatching {
                    withTimeoutOrNull(1500L) {
                        source.getMangaUpdate(manga.copy(), emptyList(), true, false).manga.thumbnail_url
                    }
                }.getOrNull()
            if (!url.isNullOrBlank()) {
                val host = runCatching { java.net.URL(url).host }.getOrNull() ?: sourceName
                val loaded = hostGate.run(host) {
                    withTimeoutOrNull(3000L) {
                        coverFinder.imageFetcher.fetchFromSource(source, url).loaded
                    }
                }
                stepMs["A"] = System.currentTimeMillis() - aStart
                if (loaded != null) {
                    val saved = coverFinder.imageFetcher.save(loaded, loaded.url)
                    if (saved != null && saved.exists() && budget.canDownload(loaded.bytes.size.toLong())) {
                        budget.add(loaded.bytes.size.toLong())
                        applyResult(manga, loaded.url, CoverOrigins.SOURCE, 1.0)
                        markState(id, true, "", "own")
                        found = "own"
                        recordSourceSuccess(sourceName)
                        Logger.i { "CoverExpress id=$id step=A ms=${stepMs["A"]} result=own url=${loaded.url}" }
                    }
                } else {
                    recordSourceFailure(sourceName)
                    if (url.contains("404").not()) { /* fall through */ }
                }
            }
        }

        // Step B: one retry (up to 2s) unless 404
        if (found == null && source != null && sourceName !in brokenSources) {
            val bStart = System.currentTimeMillis()
            val url = manga.thumbnail_url?.takeIf { it.isNotBlank() }
            if (!url.isNullOrBlank()) {
                val host = runCatching { java.net.URL(url).host }.getOrNull() ?: sourceName
                val loaded = hostGate.run(host) {
                    withTimeoutOrNull(2000L) {
                        coverFinder.imageFetcher.fetchFromSource(source, url).loaded
                    }
                }
                stepMs["B"] = System.currentTimeMillis() - bStart
                if (loaded != null) {
                    val saved = coverFinder.imageFetcher.save(loaded, loaded.url)
                    if (saved != null && saved.exists() && budget.canDownload(loaded.bytes.size.toLong())) {
                        budget.add(loaded.bytes.size.toLong())
                        applyResult(manga, loaded.url, CoverOrigins.SOURCE, 1.0)
                        markState(id, true, "", "own")
                        found = "own"
                        recordSourceSuccess(sourceName)
                        Logger.i { "CoverExpress id=$id step=B ms=${stepMs["B"]} result=own" }
                    }
                } else {
                    recordSourceFailure(sourceName)
                }
            }
        }

        // Step C: other source / public DB (up to 3s). Borrowed covers only retry
        // the title's own source, so no external download happens for them.
        if (found == null && !borrowed) {
            val cStart = System.currentTimeMillis()
            val candidate = runCatching { coverFinder.cheapPublicCover(manga) }.getOrNull()
            if (candidate != null) {
                val host = runCatching { java.net.URL(candidate.url).host }.getOrNull() ?: "public"
                val loaded = hostGate.run(host) {
                    withTimeoutOrNull(3000L) {
                        coverFinder.imageFetcher.fetchExternal(candidate.url).loaded
                    }
                }
                stepMs["C"] = System.currentTimeMillis() - cStart
                if (loaded != null) {
                    val saved = coverFinder.imageFetcher.save(loaded, candidate.url)
                    if (saved != null && saved.exists() && budget.canDownload(loaded.bytes.size.toLong())) {
                        budget.add(loaded.bytes.size.toLong())
                        applyResult(manga, candidate.url, candidate.origin, candidate.score, candidate.origin == CoverOrigins.SOURCE)
                        markState(id, true, "", "other")
                        found = "other"
                        Logger.i { "CoverExpress id=$id step=C ms=${stepMs["C"]} result=other url=${candidate.url}" }
                    }
                }
            }
            if (found == null) {
                stepMs["C"] = stepMs["C"] ?: (System.currentTimeMillis() - cStart)
            }
        }

        if (found == null) {
            markState(id, false, "no cover found", step)
            Logger.i { "CoverExpress id=$id steps=$stepMs result=missing totalMs=${System.currentTimeMillis() - titleStart}" }
            return FillResult.NONE
        }
        Logger.i { "CoverExpress id=$id steps=$stepMs result=$found totalMs=${System.currentTimeMillis() - titleStart}" }
        return if (found == "own") FillResult.OWN else FillResult.OTHER
    }

    private suspend fun applyResult(manga: Manga, url: String, origin: String, score: Double, markDone: Boolean = origin == CoverOrigins.SOURCE) {
        manga.thumbnail_url = url
        manga.cover_origin = origin
        manga.cover_score = score
        manga.cover_last_modified = System.currentTimeMillis()
        val id = manga.id ?: return
        runCatching {
            updateManga.await(
                MangaUpdate(
                    id = id,
                    thumbnailUrl = url,
                    coverLastModified = manga.cover_last_modified,
                    coverOrigin = origin,
                    coverScore = score,
                ),
            )
        }
        if (markDone) {
            runCatching { coverTitleStateStore.setRestoreFillDone(id, true) }
        }
    }

    private fun markState(id: Long, found: Boolean, error: String, step: String) {
        coverTitleStateStore.recordAttempt(id, found, error = error, step = if (found) step else step.ifBlank { "express" })
    }

    private fun recordSourceFailure(name: String) {
        val c = consecutiveFailures.getOrPut(name) { AtomicInteger(0) }
        if (c.incrementAndGet() >= 3) {
            brokenSources.add(name)
            Logger.w { "CoverExpress: source $name broken (3 failures), skipping for rest of refresh" }
        }
    }

    private fun recordSourceSuccess(name: String) {
        consecutiveFailures[name]?.set(0)
    }

    companion object {
        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences("cover_express", android.content.Context.MODE_PRIVATE)
                .getBoolean("enabled", true)
    }
}
