package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.cover.CoverRecoveryCoordinator

/** Full scan of every library title after a restore. Delegates to a manual library update. */
class LibraryHydrateJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            LibraryUpdateJob.startNow(applicationContext)
            // Hydrate step: every title still without a cover goes into the recovery queue,
            // and one coordinator drains it.
            runCatching { CoverRecoveryCoordinator.recoverLibrary(applicationContext) }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun start(context: Context) {
            runCatching { LibraryUpdateJob.startNow(context) }
        }
    }
}
