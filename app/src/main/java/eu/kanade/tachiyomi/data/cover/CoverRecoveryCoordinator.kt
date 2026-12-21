package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.source.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetLibraryManga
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
        val finder = Injekt.get<CoverFinder>()
        // Resume after process death.
        queue.resetInProgress()
        var processed = 0
        while (!isStopped && processed < MAX_PER_RUN) {
            val item = queue.next() ?: break
            processed++
            queue.markInProgress(item.id)
            val manga = getManga.awaitById(item.id)
            if (manga == null) {
                queue.markDone(item.id)
                continue
            }
            val result = runCatching { finder.find(manga) }.getOrNull()
            when (result?.outcome) {
                is CoverFinder.Outcome.Found -> queue.markDone(item.id)
                is CoverFinder.Outcome.NotFound -> queue.markNotFound(item.id)
                is CoverFinder.Outcome.TimedOut -> queue.markFailed(item.id)
                is CoverFinder.Outcome.Skipped -> queue.markDone(item.id)
                null -> queue.markFailed(item.id)
            }
        }
        queue.pruneDone()
        return Result.success()
    }

    companion object {
        const val TAG = "cover-recovery"

        /** Stops after this many titles and continues on the next run, so a big restore stays light. */
        private const val MAX_PER_RUN = 400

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

        fun enqueue(context: Context, id: Long, priority: Int = 0) {
            CoverRecoveryQueue.from(context).enqueue(id, priority)
            start(context)
        }

        /**
         * Puts every library title without a usable cover into the queue.
         * Returns the number of titles that were queued.
         */
        suspend fun enqueueMissing(context: Context): Int {
            val app = context.applicationContext
            val finder = runCatching { Injekt.get<CoverFinder>() }.getOrNull() ?: return 0
            val library = runCatching { Injekt.get<GetLibraryManga>().await() }.getOrDefault(emptyList())
            val ids = library.mapNotNull { item ->
                val manga = item.manga
                val id = manga.id ?: return@mapNotNull null
                if (manga.source == LocalSource.ID) return@mapNotNull null
                if (finder.hasCustomCover(manga)) return@mapNotNull null
                if (finder.hasValidCover(manga)) return@mapNotNull null
                id
            }
            if (ids.isEmpty()) return 0
            CoverRecoveryQueue.from(app).enqueueAll(ids)
            return ids.size
        }

        /** Starts the coordinator only when titles wait in the queue. */
        fun startIfPending(context: Context) {
            val pending = runCatching { CoverRecoveryQueue.from(context).pending() }.getOrDefault(emptyList())
            if (pending.isEmpty()) return
            start(context)
        }

        /** Restore and hydrate entry point: queue the titles without a cover, then drain them. */
        suspend fun recoverLibrary(context: Context) {
            enqueueMissing(context)
            startIfPending(context)
        }

        fun isRunning(context: Context): Boolean =
            context.workManager.getWorkInfosForUniqueWork(TAG).get().any { it.state == androidx.work.WorkInfo.State.RUNNING }
    }
}

private val android.content.Context.workManager get() = androidx.work.WorkManager.getInstance(this)
