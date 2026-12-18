package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.jobIsRunning
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetManga

class LibraryCoverSyncJob(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return withIOContext {
            try {
                val coverCache: CoverCache = Injekt.get()
                val getManga: GetManga = Injekt.get()
                val sourceManager: SourceManager = Injekt.get()
                val basePreferences: BasePreferences = Injekt.get()

                val favorites = getManga.awaitFavorites()
                val stats = linkedMapOf<String, CoverSyncReport.SourceStats>()
                fun sourceName(manga: Manga): String =
                    runCatching { (sourceManager.get(manga.source) as? Source)?.name }.getOrNull() ?: manga.source.toString()
                fun updateSource(name: String, block: (CoverSyncReport.SourceStats) -> CoverSyncReport.SourceStats) {
                    stats[name] = block(stats[name] ?: CoverSyncReport.SourceStats())
                }

                val startedAt = System.currentTimeMillis()
                var okCount = 0
                var failedCount = 0
                var skippedCount = 0
                var invalidCount = 0
                val limit = inputData.getInt(KEY_LIMIT, DEFAULT_LIMIT)
                val missing = favorites.filter { manga ->
                    val url = manga.thumbnail_url
                    if (url.isNullOrBlank()) {
                        skippedCount++
                        updateSource(sourceName(manga)) { it.copy(skipped = it.skipped + 1) }
                        return@filter false
                    }
                    val file = coverCache.getCoverFile(url, false)
                    // Treat "exists but invalid" the same as missing.
                    if (file == null || !file.exists() || !eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidCover(file)) {
                        if (file?.exists() == true) {
                            // Heal in place: drop the corrupt file so it is re-downloaded.
                            if (file.delete()) invalidCount++
                        }
                        return@filter true
                    }
                    skippedCount++
                    updateSource(sourceName(manga)) { it.copy(skipped = it.skipped + 1) }
                    false
                }.take(limit)

                val semaphore = Semaphore(3)
                missing.forEach { manga ->
                    semaphore.withPermit {
                        val source = sourceManager.get(manga.source) as? HttpSource
                        val ok = coverCache.downloadAndStore(manga, source)
                        val name = sourceName(manga)
                        if (ok) {
                            okCount++
                            updateSource(name) { it.copy(ok = it.ok + 1) }
                        } else {
                            failedCount++
                            updateSource(name) { it.copy(failed = it.failed + 1, lastError = "download failed") }
                            Logger.w { "Cover sync failed for ${manga.title} (${manga.source})" }
                        }
                    }
                }
                CoverSyncReport.save(
                    applicationContext,
                    CoverSyncReport.Report(
                        ok = okCount,
                        failed = failedCount,
                        skipped = skippedCount,
                        sources = stats,
                        timestamp = System.currentTimeMillis(),
                        invalid = invalidCount,
                        durationMs = System.currentTimeMillis() - startedAt,
                    ),
                )
                Logger.i { "Cover sync done: ${missing.size} attempted, $failedCount failed" }
                Result.success()
            } catch (e: Exception) {
                Logger.e(e) { "Cover sync failed" }
                Result.retry()
            }
        }
    }

    companion object {
        private const val TAG = "LibraryCoverSync"
        private const val KEY_LIMIT = "limit"

        const val DEFAULT_LIMIT = 40

        fun start(context: Context, limit: Int = DEFAULT_LIMIT) {
            val basePreferences: BasePreferences = Injekt.get()
            val onMobile = basePreferences.downloadCoversOnMobileData().get()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (onMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<LibraryCoverSyncJob>()
                .addTag(TAG)
                .setInputData(workDataOf(KEY_LIMIT to limit))
                .setConstraints(constraints)
                .build()
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context) = context.workManager.jobIsRunning(TAG)
    }
}
