package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.cover.CoverRecoveryCoordinator
import eu.kanade.tachiyomi.data.library.LibraryCoverSyncJob
import eu.kanade.tachiyomi.data.library.LibraryHydrateJob
import eu.kanade.tachiyomi.util.RestoreTrace
import eu.kanade.tachiyomi.util.system.workManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * Runs the post-restore work one step at a time, after a delay, so three heavy jobs
 * never start together at the end of a restore.
 */
class PostRestoreJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        RestoreTrace.log(ctx, "post-restore start")
        runCatching { LibraryCoverSyncJob.start(ctx) }
            await { LibraryCoverSyncJob.isRunning(ctx) }
            RestoreTrace.log(ctx, "post-restore cover sync done")

            runCatching { LibraryHydrateJob.start(ctx) }
            delay(10_000)
            RestoreTrace.log(ctx, "post-restore hydrate done")

            runCatching {
                CoverRecoveryCoordinator.enqueueMissing(ctx)
                CoverRecoveryCoordinator.startIfPending(ctx)
            }
            await { CoverRecoveryCoordinator.isRunning(ctx) }
            RestoreTrace.log(ctx, "post-restore cover recovery done")
        runCatching {
            ctx.getSharedPreferences("cover_express", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("pending", true).apply()
        }
        return Result.success()
    }

    private suspend fun await(running: () -> Boolean) {
        val deadline = System.currentTimeMillis() + MAX_WAIT_MS
        while (!isStopped && System.currentTimeMillis() < deadline) {
            if (!runCatching { running() }.getOrDefault(false)) {
                // Give the start a moment to register as running.
                delay(5_000)
                if (!runCatching { running() }.getOrDefault(false)) return
            }
            delay(5_000)
        }
    }

    companion object {
        private const val TAG = "PostRestore"
        private const val MAX_WAIT_MS = 15 * 60 * 1000L

        fun start(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<PostRestoreJob>()
                .addTag(TAG)
                .setConstraints(constraints)
                .setInitialDelay(60, TimeUnit.SECONDS)
                .build()
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }
    }
}
