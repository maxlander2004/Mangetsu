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
                val manga = if (id > 0) getManga.awaitById(id) else null
                if (manga != null) {
                    val result = runCatching { finder.find(manga) }.getOrNull()
                    when (result?.outcome) {
                        is CoverFinder.Outcome.NotFound -> runCatching { finder.scheduleRetry(id) }
                        is CoverFinder.Outcome.Found, is CoverFinder.Outcome.Skipped -> runCatching { finder.clearRetry(id) }
                        null -> Unit
                    }
                }
                Result.success()
            }
            MODE_RETRY -> {
                val retries = runCatching { finder.dueRetries() }.getOrDefault(emptyList())
                if (retries.isNotEmpty()) setForegroundIfPossible(0, retries.size)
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
                Result.success()
            }
            else -> findMissingCovers(finder, getLibraryManga)
        }
    }

    private suspend fun findMissingCovers(
        finder: CoverFinder,
        getLibraryManga: GetLibraryManga,
    ): Result {
        val library = getLibraryManga.await()
        val total = library.size
        var done = 0
        var own = 0
        var other = 0
        var database = 0
        val notFound = mutableListOf<CoverFinderReport.NotFound>()
        var report = CoverFinderReport.Report(total = total, running = true, timestamp = System.currentTimeMillis())
        CoverFinderReport.save(applicationContext, report)
        setForegroundIfPossible(done, total)
        for (item in library) {
            val manga = item.manga
            val id = manga.id
            try {
                if (manga.source == LocalSource.ID) {
                    own++
                } else if (finder.hasCustomCover(manga)) {
                    own++
                } else if (finder.hasValidCover(manga)) {
                    val origin = manga.cover_origin
                    when {
                        origin?.startsWith("other_source:") == true -> other++
                        origin in DATABASE_ORIGINS -> database++
                        else -> own++
                    }
                } else {
                    val result = runCatching { finder.find(manga) }.getOrNull()
                    when (val outcome = result?.outcome) {
                        is CoverFinder.Outcome.Found -> when (result.step) {
                            CoverStep.OWN_SOURCE, CoverStep.FRESH_DETAILS -> own++
                            CoverStep.OTHER_SOURCE -> other++
                            CoverStep.DATABASE -> database++
                            null -> Unit
                        }
                        is CoverFinder.Outcome.NotFound -> {
                            notFound.add(CoverFinderReport.NotFound(id ?: 0L, manga.title))
                            id?.let { runCatching { finder.scheduleRetry(it) } }
                        }
                        is CoverFinder.Outcome.Skipped -> own++
                        null -> {
                            notFound.add(CoverFinderReport.NotFound(id ?: 0L, manga.title))
                            id?.let { runCatching { finder.scheduleRetry(it) } }
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                notFound.add(CoverFinderReport.NotFound(id ?: 0L, manga.title))
            }
            done++
            report = CoverFinderReport.Report(
                total = total,
                done = done,
                ownSource = own,
                otherSources = other,
                databases = database,
                notFound = notFound.toList(),
                running = true,
                timestamp = System.currentTimeMillis(),
            )
            setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
            setForegroundIfPossible(done, total)
            if (done % 5 == 0 || done == total) {
                CoverFinderReport.save(applicationContext, report)
            }
        }
        val final = report.copy(running = false, done = total, timestamp = System.currentTimeMillis())
        CoverFinderReport.save(applicationContext, final)
        if (notFound.isNotEmpty()) scheduleRetry(applicationContext, TimeUnit.DAYS.toMillis(1))
        cancelNotification()
        return Result.success()
    }

    private suspend fun setForegroundIfPossible(done: Int, total: Int) {
        val text = if (total > 0) "$done / $total" else "Checking covers"
        val intent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, CoverFinderActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_LIBRARY_PROGRESS)
            .setContentTitle("Finding missing covers")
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
        const val ID_NOTIFICATION = -110

        const val KEY_MODE = "mode"
        const val KEY_MANGA_ID = "manga_id"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"

        const val MODE_ALL = "all"
        const val MODE_SINGLE = "single"
        const val MODE_RETRY = "retry"

        private val DATABASE_ORIGINS = setOf("anilist", "mangadex", "kitsu", "jikan")

        private const val MIN_AUTO_INTERVAL_MS = 30 * 60 * 1000L
        private const val PREFS = "cover_finder_throttle"
        private const val KEY_LAST_START = "last_start"

        private fun constraints(context: Context): Constraints {
            val onMobile = runCatching {
                Injekt.get<BasePreferences>().downloadCoversOnMobileData().get()
            }.getOrDefault(false)
            return Constraints.Builder()
                .setRequiredNetworkType(if (onMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        /** Auto starts are skipped if the last full run was less than 30 minutes ago. */
        fun startAll(context: Context, force: Boolean = false) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (!force && now - prefs.getLong(KEY_LAST_START, 0L) < MIN_AUTO_INTERVAL_MS) {
                Logger.i { "Cover finder skipped: recent run" }
                return
            }
            prefs.edit().putLong(KEY_LAST_START, now).apply()
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_ALL)
                .setInputData(workDataOf(KEY_MODE to MODE_ALL))
                .setConstraints(constraints(context))
                .build()
            context.workManager.enqueueUniqueWork(TAG_ALL, ExistingWorkPolicy.KEEP, request)
        }

        /** Runs for one title at once, when the user opens a title without a cover. */
        fun startSingle(context: Context, mangaId: Long) {
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_SINGLE)
                .setInputData(workDataOf(KEY_MODE to MODE_SINGLE, KEY_MANGA_ID to mangaId))
                .setConstraints(constraints(context))
                .build()
            context.workManager.enqueueUniqueWork(TAG_SINGLE, ExistingWorkPolicy.REPLACE, request)
        }

        fun scheduleRetry(context: Context, delayMs: Long) {
            val request = OneTimeWorkRequestBuilder<CoverFinderJob>()
                .addTag(TAG_RETRY)
                .setInputData(workDataOf(KEY_MODE to MODE_RETRY))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(constraints(context))
                .build()
            context.workManager.enqueueUniqueWork(TAG_RETRY, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun isRunning(context: Context): Boolean =
            runCatching {
                context.workManager.getWorkInfosForUniqueWork(TAG_ALL).get().any { !it.state.isFinished }
            }.getOrDefault(false)

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG_ALL)
        }
    }
}
