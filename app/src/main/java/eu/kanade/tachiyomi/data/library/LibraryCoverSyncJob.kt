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
                val missing = favorites.filter { manga ->
                    val url = manga.thumbnail_url
                    if (url.isNullOrBlank()) return@filter false
                    val file = coverCache.getCoverFile(url, false)
                    if (file?.exists() != true) return@filter true
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
                    bounds.outWidth <= 0 || bounds.outHeight <= 0
                }

                val semaphore = Semaphore(3)
                var failed = 0
                missing.forEach { manga ->
                    semaphore.withPermit {
                        val source = sourceManager.get(manga.source) as? HttpSource
                        val ok = coverCache.downloadAndStore(manga, source)
                        if (!ok) {
                            failed++
                            Logger.w { "Cover sync failed for ${manga.title} (${manga.source})" }
                        }
                    }
                }
                Logger.i { "Cover sync done: ${missing.size} attempted, $failed failed" }
                Result.success()
            } catch (e: Exception) {
                Logger.e(e) { "Cover sync failed" }
                Result.retry()
            }
        }
    }

    companion object {
        private const val TAG = "LibraryCoverSync"

        fun start(context: Context) {
            val basePreferences: BasePreferences = Injekt.get()
            val onMobile = basePreferences.downloadCoversOnMobileData().get()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (onMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<LibraryCoverSyncJob>()
                .addTag(TAG)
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
```

Need constraints: Wi-Fi by default, switch for mobile. We can set constraints when building request based on preference. But start() doesn't know preference? It can read via Injekt. Let's modify start to accept context and read BasePreferences. Add network constraint. Also battery saver respect: WorkManager constraints can set requiresBatteryNotLow(true). Let's add. For mobile data, if preference true, require network connected (CONNECTED), else UNMETERED. Use Constraints.Builder. Need import. Let's update start.<|end|><|start|> assistants to=str_replace<|channel|>analysis <|constrain|>xml<|message|><rfl:parameter name="path">
app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryCoverSyncJob.kt