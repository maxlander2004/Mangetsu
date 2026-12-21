package yokai.domain.manga.interactor

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverRecoveryCoordinator
import eu.kanade.tachiyomi.data.cover.CoverRecoveryQueue
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.util.system.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Background hydrate step: queues restored library titles that have no valid cover.
 * The covers themselves are found by one [CoverRecoveryCoordinator], which drains the queue.
 */
class FillMissingCovers(
    private val getLibraryManga: GetLibraryManga,
    private val coverFinder: CoverFinder,
) {
    suspend fun await(limit: Int = DEFAULT_LIMIT) = withIOContext {
        val context = runCatching { Injekt.get<android.app.Application>() }.getOrNull() ?: return@withIOContext
        val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
        val queue = CoverRecoveryQueue.from(context)
        var queued = 0
        for (libraryManga in library) {
            if (queued >= limit) break
            val manga = libraryManga.manga
            val id = manga.id ?: continue
            if (manga.source == LocalSource.ID) continue
            if (coverFinder.hasCustomCover(manga)) continue
            if (coverFinder.hasValidCover(manga)) continue
            queue.enqueue(id)
            queued++
        }
        Logger.i { "Cover hydrate queued $queued titles" }
        if (queued > 0) CoverRecoveryCoordinator.startIfPending(context)
    }

    companion object {
        private const val DEFAULT_LIMIT = 500
    }
}
