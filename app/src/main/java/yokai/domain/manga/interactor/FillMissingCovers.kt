package yokai.domain.manga.interactor

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.database.models.LibraryManga
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.withTimeoutOrNull
import yokai.domain.manga.models.MangaUpdate

class FillMissingCovers(
    private val getLibraryManga: GetLibraryManga,
    private val updateManga: UpdateManga,
    private val sourceManager: SourceManager,
) {
    suspend fun await(limit: Int = DEFAULT_LIMIT) = withIOContext {
        val deadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS

        val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
        val sources = sourceManager.getCatalogueSources()
            .filterIsInstance<KotatsuCatalogueSource>()
            .filter { runCatching { sourceManager.isKotatsuSourceEnabled(it.id) }.getOrDefault(false) }
        if (sources.isEmpty()) return@withIOContext

        var processed = 0
        for (libraryManga in library) {
            if (processed >= limit) break
            if (System.currentTimeMillis() >= deadline) break

            val manga = libraryManga.manga
            val id = manga.id ?: continue
            if (!manga.thumbnail_url.isNullOrBlank()) continue

            processed++
            val cover = findCover(sources, manga.title, deadline)
            if (cover != null) {
                runCatching { updateManga.await(MangaUpdate(id, thumbnailUrl = cover)) }
                    .onFailure { Logger.w(it) { "cover fallback update failed for ${manga.title}" } }
            }
        }
    }

    private suspend fun findCover(
        sources: List<KotatsuCatalogueSource>,
        title: String,
        deadline: Long,
    ): String? {
        for (source in sources) {
            if (System.currentTimeMillis() >= deadline) return null
            val remaining = (deadline - System.currentTimeMillis()).coerceAtMost(PER_SEARCH_TIMEOUT_MS)
            if (remaining <= 0) return null
            val found = withTimeoutOrNull(remaining) {
                try {
                    source.getSearchManga(1, title, FilterList()).mangas
                        .firstOrNull { !it.thumbnail_url.isNullOrBlank() }
                        ?.thumbnail_url
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Logger.w(e) { "cover fallback search failed for ${source.name}" }
                    null
                }
            }
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    companion object {
        private const val DEFAULT_LIMIT = 10
        private const val PER_SEARCH_TIMEOUT_MS = 8_000L
        private const val TOTAL_TIMEOUT_MS = 45_000L
    }
}
