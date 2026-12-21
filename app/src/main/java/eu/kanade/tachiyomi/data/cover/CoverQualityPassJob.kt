package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.UpdateManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class CoverQualityPassJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val sourceManager: SourceManager = Injekt.get()
        val coverCache: CoverCache = Injekt.get()
        val updateManga: UpdateManga = Injekt.get()
        val getLibrary: GetLibraryManga = Injekt.get()
        val coverFinder = CoverFinder(coverCache, Injekt.get(), sourceManager, updateManga, Injekt.get(), getLibrary, Injekt.get())
        val list = runCatching { getLibrary.await() }.getOrDefault(emptyList())
        var replaced = 0
        for (lm in list) {
            val m = lm.manga
            if (m.source == eu.kanade.tachiyomi.source.LocalSource.ID) continue
            if (m.cover_origin == CoverOrigins.CUSTOM || m.cover_origin == CoverOrigins.SOURCE) continue
            if (replaced >= 20) break
            val source = sourceManager.get(m.source) as? HttpSource ?: continue
            val freshUrl = withTimeoutOrNull(10_000L) {
                runCatching { source.getMangaUpdate(m.copy(), emptyList(), true, false).manga.thumbnail_url }.getOrNull()
            }
            if (freshUrl.isNullOrBlank() || freshUrl == m.thumbnail_url) continue
            val loaded = withTimeoutOrNull(10_000L) { coverFinder.imageFetcher.fetchFromSource(source, freshUrl).loaded }
            if (loaded == null) continue
            val saved = coverFinder.imageFetcher.save(loaded, freshUrl)
            if (saved == null || !saved.exists()) continue
            m.thumbnail_url = freshUrl
            m.cover_origin = CoverOrigins.SOURCE
            m.cover_last_modified = System.currentTimeMillis()
            runCatching {
                updateManga.await(yokai.domain.manga.models.MangaUpdate(
                    id = m.id ?: return@runCatching,
                    thumbnailUrl = freshUrl,
                    coverLastModified = m.cover_last_modified,
                    coverOrigin = CoverOrigins.SOURCE,
                    coverScore = 1.0,
                ))
            }
            replaced++
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "CoverQualityPass"
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresDeviceIdle(true)
                .setRequiresCharging(true)
                .build()
            val request = PeriodicWorkRequestBuilder<CoverQualityPassJob>(1, TimeUnit.DAYS)
                .addTag(TAG)
                .setConstraints(constraints)
                .build()
            context.workManager.enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}