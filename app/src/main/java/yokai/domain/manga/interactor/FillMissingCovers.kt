package yokai.domain.manga.interactor

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverOrigins
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.util.system.withIOContext
import yokai.domain.manga.models.MangaUpdate

/**
 * Background hydrate step: finds a real cover for restored library titles that
 * have no valid cover. It uses the same cover finder as the manual refresh.
 */
class FillMissingCovers(
    private val getLibraryManga: GetLibraryManga,
    private val coverFinder: CoverFinder,
) {
    suspend fun await(limit: Int = DEFAULT_LIMIT) = withIOContext {
        val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
        var processed = 0
        for (libraryManga in library) {
            if (processed >= limit) break
            val manga = libraryManga.manga
            val id = manga.id ?: continue
            if (manga.source == LocalSource.ID) continue
            if (coverFinder.hasCustomCover(manga)) continue
            if (coverFinder.hasValidCover(manga)) continue
            processed++
            val result = runCatching { coverFinder.find(manga) }
                .onFailure { Logger.w(it) { "cover hydrate failed for ${manga.title}" } }
                .getOrNull() ?: continue
            when (val outcome = result.outcome) {
                is CoverFinder.Outcome.Found -> {
                    Logger.i { "Cover found for ${manga.title} (${result.step?.label}, ${outcome.candidate.origin})" }
                }
                is CoverFinder.Outcome.NotFound -> {
                    runCatching { coverFinder.scheduleRetry(id) }
                }
                is CoverFinder.Outcome.TimedOut -> {
                    runCatching { coverFinder.scheduleRetry(id) }
                }
                is CoverFinder.Outcome.Skipped -> Unit
            }
        }
    }

    companion object {
        private const val DEFAULT_LIMIT = 500
    }
}
