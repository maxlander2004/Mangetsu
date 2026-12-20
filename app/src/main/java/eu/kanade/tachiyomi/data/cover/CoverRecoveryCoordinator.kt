package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetManga

/**
 * Single coordinator that drains [CoverRecoveryQueue]. New ids enqueued while it runs are picked
 * up by the same run (APPEND_OR_REPLACE), so recovery and search overlap safely.
 */
class CoverRecoveryCoordinator(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val queue = CoverRecoveryQueue.from(applicationContext)
        val getManga = Injekt.get<GetManga>()
        // Resume after process death.
        queue.resetInProgress()
        while (!isStopped) {
            val item = queue.next() ?: break
            queue.markInProgress(item.id)
            val manga = getManga.awaitById(item.id)
            if (manga == null) {
                queue.markDone(item.id)
                continue
            }
            val finder = Injekt.get<CoverFinder>()
            val result = runCatching { finder.find(manga) }.getOrNull()
            when (result?.outcome) {
                is CoverFinder.Outcome.Found -> queue.markDone(item.id)
                is CoverFinder.Outcome.NotFound -> queue.markNotFound(item.id)
                is CoverFinder.Outcome.TimedOut -> queue.markFailed(item.id)
                is CoverFinder.Outcome.Skipped -> queue.markDone(item.id)
                null -> queue.markFailed(item.id)
            }
        }
        return Result.success()
    }

    companion object {
        const val TAG = "cover-recovery"

        fun start(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<CoverRecoveryCoordinator>()
                .addTag(TAG)
                .setConstraints(constraints)
                .build()
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun enqueue(context: Context, id: Long) {
            CoverRecoveryQueue.from(context).enqueue(id)
            start(context)
        }

        fun isRunning(context: Context): Boolean =
            context.workManager.getWorkInfosForUniqueWork(TAG).get().any { it.state == androidx.work.WorkInfo.State.RUNNING }
    }
}

private val android.content.Context.workManager get() = androidx.work.WorkManager.getInstance(this)
