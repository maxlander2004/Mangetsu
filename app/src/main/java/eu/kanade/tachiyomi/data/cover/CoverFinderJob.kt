package eu.kanade.tachiyomi.data.cover

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications.CHANNEL_LIBRARY_PROGRESS
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.ui.coverfinder.CoverFinderActivity
import eu.kanade.tachiyomi.util.system.workManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.GetManga

/** Finds covers for library titles. Used by the Library menu, title open, and retries. */
class CoverFinderJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val finder = Injekt.get<CoverFinder>()
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getManga = Injekt.get<GetManga>()
        val mode = inputData.getString(KEY_MODE) ?: MODE_ALL
        return when (mode) {
            MODE_SINGLE -> {
                val id = inputData.getLong(KEY_MANGA_ID, -1L)
                runSingle(finder, getManga, id)
            }
            MODE_RETRY -> runRetries(finder, getManga)
            MODE_BULK -> searchOtherSources(finder, getLibraryManga)
            else -> findMissingCovers(finder, getLibraryManga, resume = mode == MODE_RESUME)
        }
    }

    private suspend fun runSingle(finder: CoverFinder, getManga: GetManga, id: Long): Result {
        val manga = if (id > 0) getManga.awaitById(id) else null
        if (manga != null) {
            val result = runCatching { finder.find(manga) }.getOrNull()
            when (result?.outcome) {
                is CoverFinder.Outcome.NotFound -> runCatching { finder.scheduleRetry(id) }
                        is CoverFinder.Outcome.TimedOut -> runCatching { finder.scheduleRetry(id) }
                is CoverFinder.Outcome.Found, is CoverFinder.Outcome.Skipped -> runCatching { finder.clearRetry(id) }
                null -> Unit
            }
        }
        return Result.success()
    }

    private suspend fun runRetries(finder: CoverFinder, getManga: GetManga): Result {
        val retries = runCatching { finder.dueRetries() }.getOrDefault(emptyList())
        if (retries.isNotEmpty()) setForegroundIfPossible(0, retries.size, "Finding missing covers")
        try {
            for (retry in retries) {
                val manga = getManga.awaitById(retry.mangaId) ?: run {
                    finder.clearRetry(retry.mangaId)
                    continue
                }
                if (finder.hasValidCover(manga) || finder.hasCustomCover(manga)) {
                    finder.clearRetry(retry.mangaId)
                    continue
                }
                val result = runCatching { finder.find(manga) }.getOrNull()
                when (result?.outcome) {
                    is CoverFinder.Outcome.NotFound -> {
                        finder.scheduleRetry(retry.mangaId)
                    }
                    is CoverFinder.Outcome.TimedOut -> {
                        finder.scheduleRetry(retry.mangaId)
                        Logger.i { "Cover still missing for ${manga.title}" }
                    }
                    is CoverFinder.Outcome.Found, is CoverFinder.Outcome.Skipped -> finder.clearRetry(retry.mangaId)
                    null -> Unit
                }
            }
        } finally {
            cancelNotification()
        }
        scheduleRetry(applicationContext, TimeUnit.DAYS.toMillis(1))
        return Result.success()
    }

    /**
     * Checks every title. [resume] continues a stopped run with the titles it did not reach,
     * so the user never loses their place and no title is checked twice.
     */
    private suspend fun findMissingCovers(
        finder: CoverFinder,
        getLibraryManga: GetLibraryManga,
        resume: Boolean,
    ): Result {
        val library = getLibraryManga.await()
        val byId = library.mapNotNull { item -> item.manga.id?.let { it to item.manga } }.toMap()
        val previous = CoverFinderProgressStore.load(applicationContext)
        val start = if (resume && previous.checkedIds.isNotEmpty()) previous else CoverRunProgress()
        val pending = CoverRunRules.pendingIds(byId.keys.toList(), start.checkedIds, resume)
        // The count covers exactly the titles this run checks: the ones an earlier run
        // already did plus the ones that wait now. So "done" can reach "total".
        val alreadyChecked = start.checkedIds.count { it in byId }
        val total = alreadyChecked + pending.size
        var progress = start.copy(state = CoverRunState.RUNNING, total = total, updatedAt = System.currentTimeMillis())
        if (progress.startedAt == 0L) progress = progress.copy(startedAt = progress.updatedAt)
        CoverFinderProgressStore.save(applicationContext, progress)
        setForegroundIfPossible(progress.checked, total, "Finding missing covers")
        val titleStateStore = CoverTitleStateStore(applicationContext)
        // A small pool searches several titles at once. One lock keeps the progress counters right.
        val progressLock = Mutex()
        val nextIndex = AtomicInteger(0)
        try {
            coroutineScope {
                val workers = minOf(MAX_PARALLEL_TITLES, pending.size)
                repeat(workers) {
                    launch(Dispatchers.IO) {
                        while (isActive && !isStopped) {
                            val index = nextIndex.getAndIncrement()
                            if (index >= pending.size) break
                            val id = pending[index]
                            val manga = byId[id]
                            val counts = if (manga == null) TitleCounts() else handleTitle(finder, manga)
                            titleStateStore.setRestoreFillDone(id)
                            progressLock.withLock {
                                progress = progress.copy(
                                    checkedIds = progress.checkedIds + id,
                                    ownSource = progress.ownSource + counts.own,
                                    otherSources = progress.otherSources + counts.other,
                                    databases = progress.databases + counts.database,
                                    updatedAt = System.currentTimeMillis(),
                                )
                                val done = progress.checked
                                if (done % SAVE_EVERY == 0 || done >= total) {
                                    CoverFinderProgressStore.save(applicationContext, progress)
                                    setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                                    setForegroundIfPossible(done, total, "Finding missing covers")
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            CoverFinderProgressStore.save(
                applicationContext,
                CoverRunRules.stopped(progress, System.currentTimeMillis()),
            )
            throw e
        }

        val remaining = pending.count { it !in progress.checkedIds }
        val stoppedEarly = isStopped || remaining > 0
        if (stoppedEarly) {
            CoverFinderProgressStore.save(
                applicationContext,
                CoverRunRules.stopped(progress, System.currentTimeMillis()),
            )
        } else {
            CoverFinderProgressStore.save(
                applicationContext,
                CoverRunRules.finished(progress, total, System.currentTimeMillis()),
            )
            if (progress.checkedIds.isNotEmpty()) {
                scheduleRetry(applicationContext, TimeUnit.DAYS.toMillis(1))
            }
            // Final summary notification.
            runCatching {
                val recovered = progress.ownSource + progress.otherSources + progress.databases
                val stillMissing = (total - recovered).coerceAtLeast(0)
                val nm = androidx.core.app.NotificationManagerCompat.from(applicationContext)
                val n = androidx.core.app.NotificationCompat.Builder(applicationContext, eu.kanade.tachiyomi.data.notification.Notifications.CHANNEL_LIBRARY_PROGRESS)
                    .setContentTitle("Covers")
                    .setContentText("Covers: $recovered recovered, $stillMissing still missing")
                    .setSmallIcon(eu.kanade.tachiyomi.R.drawable.ic_mangetsu_notification)
                    .setAutoCancel(true)
                    .build()
                nm.notify(9912, n)
            }
        }
        cancelNotification()
        return Result.success()
    }

    /** What one title added to the run counters. */
    private data class TitleCounts(val own: Int = 0, val other: Int = 0, val database: Int = 0)

    /** Checks one title and returns what it added. Safe to run on several titles at once. */
    private suspend fun handleTitle(
        finder: CoverFinder,
        manga: eu.kanade.tachiyomi.domain.manga.models.Manga,
    ): TitleCounts {
        val id = manga.id ?: return TitleCounts()
        return try {
            when {
                manga.source == LocalSource.ID -> TitleCounts(own = 1)
                finder.hasCustomCover(manga) -> TitleCounts(own = 1)
                finder.hasValidCover(manga) -> {
                    val origin = manga.cover_origin
                    when {
                        origin?.startsWith("other_source:") == true -> TitleCounts(other = 1)
                        origin in DATABASE_ORIGINS -> TitleCounts(database = 1)
                        else -> TitleCounts(own = 1)
                    }
                }
                else -> {
                    val result = runCatching { finder.find(manga) }.getOrNull()
                    when (result?.outcome) {
                        is CoverFinder.Outcome.Found -> when (result.step) {
                            CoverStep.OWN_SOURCE, CoverStep.FRESH_DETAILS -> TitleCounts(own = 1)
                            CoverStep.OTHER_SOURCE -> TitleCounts(other = 1)
                            CoverStep.DATABASE -> TitleCounts(database = 1)
                            null -> TitleCounts()
                        }
                        is CoverFinder.Outcome.NotFound -> {
                            runCatching { finder.scheduleRetry(id) }
                            TitleCounts()
                        }
                        is CoverFinder.Outcome.TimedOut -> {
                            runCatching { finder.scheduleRetry(id) }
                            TitleCounts()
                        }
                        is CoverFinder.Outcome.Skipped -> TitleCounts(own = 1)
                        null -> {
                            runCatching { finder.scheduleRetry(id) }
                            TitleCounts()
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.w(e) { "Cover search failed for ${manga.title}" }
            TitleCounts()
        }
    }

    /**
     * Bulk run: relaxed search of all other sources and databases for every title without a
     * cover. Exact matches are applied; the rest are saved as proposals for the review screen.
     */
    private suspend fun searchOtherSources(
        finder: CoverFinder,
        getLibraryManga: GetLibraryManga,
    ): Result {
        val library = getLibraryManga.await()
        val previous = CoverProposalStore.load(applicationContext)
        // An unfinished run is continued, also after a process restart (state RUNNING).
        val resume = previous.checkedIds.isNotEmpty() &&
            previous.state != CoverRunState.FINISHED &&
            previous.state != CoverRunState.IDLE
        val checked = if (resume) previous.checkedIds else emptySet()
        val proposals = if (resume) previous.proposals.toMutableList() else mutableListOf()
        var data = CoverProposalData(
            state = CoverRunState.RUNNING,
            total = library.size,
            checkedIds = checked,
            proposals = proposals,
            updatedAt = System.currentTimeMillis(),
        )
        CoverProposalStore.save(applicationContext, data)
        setForegroundIfPossible(checked.size, library.size, "Searching other sources")
        val missing = library.filter { item ->
            val manga = item.manga
            manga.id != null && manga.id !in checked &&
                manga.source != LocalSource.ID &&
                !finder.hasCustomCover(manga) &&
                !finder.hasValidCover(manga)
        }
        try {
            for ((index, item) in missing.withIndex()) {
                if (isStopped) break
                val manga = item.manga
                val id = manga.id ?: continue
                val candidates = runCatching { finder.relaxedCandidates(manga) }.getOrDefault(emptyList())
                val auto = candidates.filter { CoverMatchBadge.isExact(it.score) }
                val review = candidates.filterNot { CoverMatchBadge.isExact(it.score) }.toMutableList()
                val autoCandidate = auto.firstOrNull()
                val autoApplied = autoCandidate != null &&
                    runCatching { finder.applyAuto(manga, autoCandidate) }.getOrDefault(false)
                if (!autoApplied && autoCandidate != null) {
                    // The exact match could not be loaded: keep it for the review screen.
                    review.add(0, autoCandidate)
                }
                if (review.isNotEmpty()) {
                    proposals.removeAll { it.mangaId == id }
                    proposals += CoverProposal(
                        mangaId = id,
                        title = manga.title,
                        candidates = review.take(3).map { c ->
                                                         CoverProposalCandidate(c.url, c.sourceName, c.matchedTitle, c.score, c.origin, c.sourceId)
                        },
                    )
                }
                data = data.copy(
                    checkedIds = data.checkedIds + id,
                    proposals = proposals.toList(),
                    updatedAt = System.currentTimeMillis(),
                )
                if (index % 3 == 0 || index == missing.lastIndex) {
                    CoverProposalStore.save(applicationContext, data)
                    setProgress(workDataOf(KEY_DONE to data.checkedIds.size, KEY_TOTAL to library.size))
                    setForegroundIfPossible(data.checkedIds.size, library.size, "Searching other sources")
                }
            }
        } catch (e: CancellationException) {
            CoverProposalStore.save(applicationContext, data.copy(state = CoverRunState.STOPPED))
            throw e
        }
        CoverProposalStore.save(
            applicationContext,
            data.copy(
                state = if (isStopped) CoverRunState.STOPPED else CoverRunState.FINISHED,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        cancelNotification()
        return Result.success()
    }

    private suspend fun setForegroundIfPossible(done: Int, total: Int, title: String) {
        val text = if (total > 0) "$done / $total" else "Checking covers"
        val intent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, CoverFinderActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_LIBRARY_PROGRESS)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mangetsu_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(intent)
        if (total > 0) builder.setProgress(total, done, false) else builder.setProgress(0, 0, true)
        builder.addAction(
            R.drawable.ic_close_24dp,
            "Cancel",
            NotificationReceiver.cancelCoverFinderPendingBroadcast(applicationContext),
        )
        val notification = builder.build()
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(ID_NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(ID_NOTIFICATION, notification)
            }
            setForeground(info)
        }
    }

    private fun cancelNotification() {
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(applicationContext).cancel(ID_NOTIFICATION)
        }
    }

    companion object {
        const val TAG_ALL = "CoverFinderAll"
        const val TAG_SINGLE = "CoverFinderSingle"
        const val TAG_RETRY = "CoverFinderRetry"
        const val TAG_BULK = "CoverFinderBulk"
        const val ID_NOTIFICATION = -110

        const val KEY_MODE = "mode"
        const val KEY_MANGA_ID = "manga_id"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"

        /** Titles searched at the same time. One AniList batch serves all of them. */
        private const val MAX_PARALLEL_TITLES = 4

        /** Saves the run progress after this many titles. */
        private const val SAVE_EVERY = 5

        const val MODE_ALL = "all"
        const val MODE_RESUME = "resume"
        const val MODE_SINGLE = "single"
        const val MODE_RETRY = "retry"
        const val MODE_BULK = "bulk"

        private val DATABASE_ORIGINS = setOf("anilist", "mangadex", "kitsu", "jikan")

        private const val PREFS = "cover_finder_throttle"
        private const val KEY_LAST_START = "last_start"

        private fun constraints(context: Context, manual: Boolean): Constraints {
            val builder = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
            // A run the user started by hand must not wait for the battery.
            if (!manual) builder.setRequiresBatteryNotLow(true)
            return builder.build()
        }

        private fun shouldSkipOnMetered(context: Context): Boolean {
            val prefs = runCatching { Injekt.get<BasePreferences>() }.getOrNull() ?: return false
            val onMobilePref = runCatching { prefs.downloadCoversOnMobileData().get() }.getOrDefault(false)
            if (!onMobilePref) {
                // master off switch: never on mobile data
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                if (cm?.isActiveNetworkMetered == true) return true
            }
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val network = cm?.activeNetwork
            val caps = if (network != null) cm.getNetworkCapabilities(network) else null
            val roaming = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) == false
            val dataSaver = cm?.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            if (roaming || dataSaver) return true
            return false
        }

        /**
         * Starts a new run from the beginning. [force] is a tap from the user: it replaces a
         * queued or waiting job, so the tap always has an effect.
         */
        fun startAll(context: Context, force: Boolean = false, resume: Boolean = false) {
            // Automatic (non-forced) cover runs are disabled: covers are recovered during
            // backup restore and re-checked during a library refresh. Manual taps use force.
            if (!force) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_LAST_START, System.currentTimeMillis()).apply()
            val mode = if (resume) MODE_RESUME else MODE_ALL
            val progress = CoverFinderProgressStore.load(context)
            if (resume && progress.checkedIds.isEmpty()) {
                // Nothing to continue: behave like a normal start.
                return startAll(context, force = force, resume = false)
            }
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_ALL)
                .setInputData(workDataOf(KEY_MODE to mode))
                .setConstraints(constraints(context, manual = force))
                .build()
            val policy = if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
            val existing = workInfo(context, TAG_ALL)
            val now = System.currentTimeMillis()
            val willReplace = force || existing == null || existing.state.isFinished
            if (willReplace) {
                // Show the new state at once, even before WorkManager starts the worker.
                CoverFinderProgressStore.save(
                    context,
                    if (resume) {
                        progress.copy(state = CoverRunState.WAITING, updatedAt = now)
                    } else {
                        CoverRunProgress(state = CoverRunState.WAITING, updatedAt = now)
                    },
                )
            }
            context.workManager.enqueueUniqueWork(TAG_ALL, policy, request)
        }

        /** Starts the relaxed bulk search for every title still without a cover. */
        fun startBulk(context: Context) {
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_BULK)
                .setInputData(workDataOf(KEY_MODE to MODE_BULK))
                .setConstraints(constraints(context, manual = true))
                .build()
            context.workManager.enqueueUniqueWork(TAG_BULK, ExistingWorkPolicy.REPLACE, request)
        }

        /** Runs for one title at once, when the user opens a title without a cover. */
        fun startSingle(context: Context, mangaId: Long) {
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_SINGLE)
                .setInputData(workDataOf(KEY_MODE to MODE_SINGLE, KEY_MANGA_ID to mangaId))
                .setConstraints(constraints(context, manual = true))
                .build()
            context.workManager.enqueueUniqueWork(TAG_SINGLE, ExistingWorkPolicy.REPLACE, request)
        }

        fun scheduleRetry(context: Context, delayMs: Long) {
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_RETRY)
                .setInputData(workDataOf(KEY_MODE to MODE_RETRY))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(constraints(context, manual = false))
                .build()
            context.workManager.enqueueUniqueWork(TAG_RETRY, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun isRunning(context: Context): Boolean = workInfo(context, TAG_ALL)?.state == WorkInfo.State.RUNNING

        fun uniqueWorkInfo(context: Context, tag: String): WorkInfo? = workInfo(context, tag)

        private fun workInfo(context: Context, tag: String): WorkInfo? =
            runCatching {
                context.workManager.getWorkInfosForUniqueWork(tag).get().lastOrNull()
            }.getOrNull()

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG_ALL)
        }

        fun stopBulk(context: Context) {
            context.workManager.cancelUniqueWork(TAG_BULK)
        }
    }
}
