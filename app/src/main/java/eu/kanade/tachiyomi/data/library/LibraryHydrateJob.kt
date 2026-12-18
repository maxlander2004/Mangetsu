package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Full scan of every library title after a restore. Delegates to a manual library update. */
class LibraryHydrateJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            LibraryUpdateJob.startNow(applicationContext)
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