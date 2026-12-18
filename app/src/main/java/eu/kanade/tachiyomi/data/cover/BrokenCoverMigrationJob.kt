package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.workManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.manga.interactor.GetManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate

class BrokenCoverMigrationJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withIOContext {
        try {
            val coverCache: CoverCache = Injekt.get()
            val getManga: GetManga = Injekt.get()
            val updateManga: UpdateManga = Injekt.get()
            val favorites = getManga.awaitFavorites()
            var removed = 0
            for (manga in favorites) {
                val url = manga.thumbnail_url ?: continue
                val file = coverCache.getCoverFile(url, false) ?: continue
                if (!file.exists()) continue
                if (eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidCover(file)) continue
                file.delete()
                removed++
                runCatching { updateManga.await(MangaUpdate(id = manga.id!!, coverOrigin = null)) }
            }
            // Remove orphan invalid files in the covers folder.
            val dir = coverCache.cacheDir
            dir.listFiles()?.forEach { f ->
                if (f.isFile && !eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidCover(f)) {
                    f.delete()
                    removed++
                }
            }
            Logger.i { "BrokenCoverMigration: removed $removed broken covers" }
            Result.success()
        } catch (e: Exception) {
            Logger.e(e) { "BrokenCoverMigration failed" }
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "BrokenCoverMigration"

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<BrokenCoverMigrationJob>()
                .addTag(TAG)
                .build()
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }
    }
}