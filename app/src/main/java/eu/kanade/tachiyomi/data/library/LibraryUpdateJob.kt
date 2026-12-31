package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import co.touchlab.kermit.Logger
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverTitleStateRules
import eu.kanade.tachiyomi.data.cover.CoverTitleStateStore
import eu.kanade.tachiyomi.data.cover.CoverOrigins
import eu.kanade.tachiyomi.data.database.models.Category
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.LibraryManga
import eu.kanade.tachiyomi.data.database.models.prepareCoverUpdate
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.CloudflareBackgroundRequests
import eu.kanade.tachiyomi.network.CloudflareHostState
import eu.kanade.tachiyomi.data.preference.DEVICE_BATTERY_NOT_LOW
import eu.kanade.tachiyomi.data.preference.DEVICE_CHARGING
import eu.kanade.tachiyomi.data.preference.DEVICE_ONLY_ON_WIFI
import eu.kanade.tachiyomi.data.preference.MANGA_HAS_UNREAD
import eu.kanade.tachiyomi.data.preference.MANGA_NON_COMPLETED
import eu.kanade.tachiyomi.data.preference.MANGA_NON_READ
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithSource
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithTrackServiceTwoWay
import eu.kanade.tachiyomi.util.manga.MangaShortcutManager
import eu.kanade.tachiyomi.util.isLocal
import eu.kanade.tachiyomi.util.shouldDownloadNewChapters
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import eu.kanade.tachiyomi.util.system.e
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import java.io.File
import java.lang.ref.WeakReference
import java.util.Date
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.category.interactor.GetCategories
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate
import yokai.domain.manga.models.cover
import yokai.domain.track.interactor.GetTrack
import yokai.domain.track.interactor.InsertTrack
import yokai.i18n.MR
import yokai.util.lang.getString

class LibraryUpdateJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val getCategories: GetCategories = Injekt.get()
    private val getChapter: GetChapter = Injekt.get()

    private val coverCache: CoverCache = Injekt.get()
    private val sourceManager: SourceManager = Injekt.get()
    private val preferences: PreferencesHelper = Injekt.get()
    private val downloadManager: DownloadManager = Injekt.get()
    private val trackManager: TrackManager = Injekt.get()
    private val mangaShortcutManager: MangaShortcutManager = Injekt.get()
    private val getLibraryManga: GetLibraryManga = Injekt.get()
    private val updateManga: UpdateManga = Injekt.get()
    private val getTrack: GetTrack = Injekt.get()
    private val insertTrack: InsertTrack by injectLazy()
    private val fillMissingCovers: yokai.domain.manga.interactor.FillMissingCovers by injectLazy()
    private val coverFinder: CoverFinder by injectLazy()

    private val coverFixedCount = AtomicInteger(0)
    private val notCheckedCount = AtomicInteger(0)
    private val coverTitleStateStore = CoverTitleStateStore(context)
    private val coverRefreshCount = AtomicInteger(0)
    private var coverExpressResult: eu.kanade.tachiyomi.data.cover.CoverExpress.Result? = null
    private val circuitBreaker = LibraryUpdateCircuitBreaker()

    private var extraDeferredJobs = mutableListOf<Deferred<Any>>()

    private val extraScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val emitScope = MainScope()

    private val mangaToUpdate = mutableListOf<LibraryManga>()

    private val mangaToUpdateMap = mutableMapOf<Long, List<LibraryManga>>()

    private val categoryIds = mutableSetOf<Int>()

    // List containing new updates
    private val newUpdates = mutableMapOf<LibraryManga, Array<Chapter>>()

    // Count of titles whose chapter list was imported (not new chapters).
    private val importedChapterListsCount = AtomicInteger(0)

    // List containing failed updates
    private val failedUpdates = mutableMapOf<Manga, String?>()

    // Titles skipped because their host needs a captcha check (not counted as failed).
    private val captchaUpdates = mutableMapOf<Manga, String?>()

    // List containing skipped updates
    private val skippedUpdates = mutableMapOf<Manga, String?>()

    val count = AtomicInteger(0)
    private val sourceNotCheckedCounts = mutableMapOf<Long, Int>()

    // Boolean to determine if user wants to automatically download new chapters.
    private val downloadNew: Boolean = preferences.downloadNewChapters().get()

    // Boolean to determine if DownloadManager has downloads
    private var hasDownloads = false

    private val requestSemaphore = Semaphore(2)

    private val removedMangaPrefs by lazy { context.getSharedPreferences("mangetsu_removed_manga", Context.MODE_PRIVATE) }

    private val sourceFailureCounts = mutableMapOf<Long, Int>()
    private val sourceLastFailureAt = mutableMapOf<Long, Long>()
    private val failedSourceBackoff = eu.kanade.tachiyomi.data.cache.FailedSourceBackoff()
    private val sourceVisitedCounts = mutableMapOf<Long, Int>()
    private val sourceFailureLogCounts = mutableMapOf<Long, Int>()
    private val cloudflareSources = mutableSetOf<Long>()

    private fun removedMangaIds(): Set<String> = removedMangaPrefs.getStringSet("ids", emptySet()) ?: emptySet()

    private fun isRemovedManga(id: Long?): Boolean = id != null && removedMangaIds().contains(id.toString())

    private fun markRemovedManga(id: Long?) {
        if (id == null) return
        val updated = removedMangaIds().toMutableSet()
        updated.add(id.toString())
        removedMangaPrefs.edit().putStringSet("ids", updated).apply()
    }

    // For updates delete removed chapters if not preference is set as well
    private val deleteRemoved by lazy { preferences.deleteRemovedChapters().get() != 1 }

    private val notifier = LibraryUpdateNotifier(context.localeContext)

    override suspend fun doWork(): Result {
        if (tags.contains(WORK_NAME_AUTO)) {
            val preferences = Injekt.get<PreferencesHelper>()
            val restrictions = preferences.libraryUpdateDeviceRestriction().get()
            if ((DEVICE_ONLY_ON_WIFI in restrictions) && !context.isConnectedToWifi()) {
                return Result.failure()
            }

            // Find a running manual worker. If exists, try again later
            if (instance != null) {
                return Result.retry()
            }
        }

        tryToSetForeground()

        instance = WeakReference(this)
        if (tags.contains(WORK_NAME_MANUAL)) {
            // A manual refresh run may prompt for Cloudflare once per host.
            CloudflareHostState.beginRefreshRun()
        }
        importedChapterListsCount.set(0)
        LibraryUpdateReport.clear()

        val target = inputData.getString(KEY_TARGET)?.let { Target.valueOf(it) } ?: Target.CHAPTERS

        // If this is a chapter update, set the last update time to now
        if (target == Target.CHAPTERS) {
            preferences.libraryUpdateLastTimestamp().set(Date().time)
        }

        val savedMangasList = inputData.getLongArray(KEY_MANGAS)?.asList()?.plus(extraManga)
        extraManga = emptyList()

        val mangaList = (
            if (savedMangasList != null) {
                val mangas =
                    getLibraryManga.await()
                        .filter { it.manga.id in savedMangasList }
                        .distinctBy { it.manga.id }
                val categoryId = inputData.getInt(KEY_CATEGORY, -1)
                if (categoryId > -1) categoryIds.add(categoryId)
                mangas
            } else {
                getMangaToUpdate()
            }
            ).let { list ->
                val sourceFilter = inputData.getLong(KEY_SOURCE, -1L)
                if (sourceFilter >= 0L) list.filter { it.manga.source == sourceFilter } else list
            }.sortedBy { it.manga.title }

        return withIOContext {
            try {
                val coverTitles = if (target == Target.CHAPTERS) {
                    mangaList.map { it.manga }.filter { m ->
                        if (m.isLocal()) return@filter false
                        if (runCatching { coverFinder.hasCustomCover(m) }.getOrDefault(false)) return@filter false
                        val borrowed = m.cover_origin != null &&
                            m.cover_origin != eu.kanade.tachiyomi.data.cover.CoverOrigins.SOURCE &&
                            m.cover_origin != eu.kanade.tachiyomi.data.cover.CoverOrigins.CUSTOM
                        if (borrowed) return@filter true
                        val hasValid = runCatching { coverFinder.hasValidCover(m) }.getOrDefault(false)
                        if (hasValid) return@filter false
                        val id = m.id ?: return@filter false
                        val state = coverTitleStateStore.get(id)
                        eu.kanade.tachiyomi.data.cover.CoverTitleStateRules.shouldRecheckOnRefresh(
                            restoreFillDone = state.restoreFillDone,
                            missAttempts = state.missAttempts,
                            lastCheckedAt = state.checkedAt,
                            now = System.currentTimeMillis(),
                            hasValidCover = false,
                        )
                    }.distinctBy { it.id }.take(eu.kanade.tachiyomi.data.cover.CoverTitleStateRules.REFRESH_CAP)
                } else emptyList()
                val expressDeferred = if (coverTitles.isNotEmpty() && eu.kanade.tachiyomi.data.cover.CoverExpress.isEnabled(context)) {
                    kotlinx.coroutines.coroutineScope {
                        async {
                            val ce = eu.kanade.tachiyomi.data.cover.CoverExpress(
                                context, coverFinder, coverCache, sourceManager, updateManga,
                                eu.kanade.tachiyomi.data.cover.CoverTitleStateStore(context),
                            )
                            ce.run(coverTitles, this)
                        }
                    }
                } else null
                launchTarget(target, mangaList)
                coverExpressResult = expressDeferred?.await()
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) {
                    // Assume success although cancelled
                    finishUpdates(true)
                    Result.success()
                } else {
                    Logger.e(e) { "Failed to update library" }
                    Result.failure()
                }
            } finally {
                instance = null
                sendUpdate(null)
                notifier.cancelProgressNotification()
                // Mark the one-time hydrate scan as done once any update completes.
                runCatching {
                    context.getSharedPreferences("mangetsu_hydrate", Context.MODE_PRIVATE)
                        .edit().putBoolean("done_v1", true).apply()
                }
                // Do not auto-run the cover finder on a library refresh: it searches several
                // external sources per title and can consume a lot of mobile data. Users can
                // trigger cover repair manually from the library menu instead.
                // if (tags.contains(WORK_NAME_MANUAL)) {
                //     runCatching { fillMissingCovers.await(limit = 500) }
                // }
                // Cover sync is now manual (see LibraryController "Find missing covers").
                // Do not auto-drain the cover recovery queue during a refresh: that would
                // download many covers and use a lot of mobile data. Users can trigger it.
                // runCatching {
                //     eu.kanade.tachiyomi.data.cover.CoverRecoveryCoordinator.startIfPending(context)
                // }
            }
        }
    }

    private suspend fun launchTarget(target: Target, mangaToAdd: List<LibraryManga>) {
        if (target == Target.CHAPTERS) {
            sendUpdate(STARTING_UPDATE_SOURCE)
        }
        when (target) {
            Target.CHAPTERS -> updateChaptersJob(filterMangaToUpdate(mangaToAdd))
            Target.DETAILS -> updateDetails(mangaToAdd)
            else -> updateTrackings(mangaToAdd)
        }
    }

    private suspend fun sendUpdate(mangaId: Long?) {
        if (isStopped) {
            updateMutableFlow.tryEmit(mangaId)
        } else {
            emitScope.launch { updateMutableFlow.emit(mangaId) }
        }
    }

    private suspend fun updateChaptersJob(mangaToAdd: List<LibraryManga>) {
        // Initialize the variables holding the progress of the updates.
        mangaToUpdate.addAll(mangaToAdd)
        mangaToUpdateMap.putAll(mangaToAdd.groupBy { it.manga.source })
        checkIfMassiveUpdate()
        coroutineScope {
            val sources = mangaToUpdateMap.keys.filter { source ->
                val count = sourceFailureCounts[source] ?: 0
                val last = sourceLastFailureAt[source] ?: 0L
                !failedSourceBackoff.shouldSkip(last, count)
            }
            val list = sources.map { source ->
                async {
                    val host = sourceHost(source)
                    if (host != null) CloudflareBackgroundRequests.begin(host)
                    try {
                        requestSemaphore.withPermit { updateMangaInSource(source) }
                    } catch (e: Exception) {
                        Logger.e(e) { "Unable to update manga" }
                        false
                    } finally {
                        if (host != null) CloudflareBackgroundRequests.end(host)
                    }
                }
            }
            val results = list.awaitAll()
            if (!hasDownloads) {
                hasDownloads = results.any { it }
            }
            finishUpdates()
        }
    }

    /**
     * Method that updates the details of the given list of manga. It's called in a background
     * thread, so it's safe to do heavy operations or network calls here.
     *
     * @param mangaToUpdate the list to update
     */
    private suspend fun updateDetails(mangaToUpdate: List<LibraryManga>) = coroutineScope {
        // Initialize the variables holding the progress of the updates.
        val count = AtomicInteger(0)
        val asyncList = mangaToUpdate.groupBy { it.manga.source }.values.map { list ->
            async {
                val host = sourceHost(list.first().manga.source)
                if (host != null) CloudflareBackgroundRequests.begin(host)
                try {
                  requestSemaphore.withPermit {
                    list.forEach { manga ->
                        ensureActive()
                        val source = sourceManager.get(manga.manga.source) as? CatalogueSource ?: return@async
                        notifier.showProgressNotification(
                            manga.manga,
                            count.andIncrement,
                            mangaToUpdate.size,
                        )
                        ensureActive()
                        val networkManga = try {
                            source.getMangaUpdate(
                                manga = manga.manga.copy(),
                                chapters = emptyList(),
                                fetchDetails = true,
                                fetchChapters = false,
                            ).manga
                        } catch (e: java.lang.Exception) {
                            Logger.e(e)
                            null
                        }
                        if (networkManga != null) {
                            val borrowedCover = manga.manga.cover_origin != null &&
                                manga.manga.cover_origin != CoverOrigins.SOURCE &&
                                manga.manga.cover_origin != CoverOrigins.CUSTOM
                            val oldThumbnailUrl = manga.manga.thumbnail_url
                            val oldCoverOrigin = manga.manga.cover_origin
                            if (!(borrowedCover && coverFinder.hasValidCover(manga.manga))) {
                                manga.manga.prepareCoverUpdate(coverCache, networkManga, false)
                            }
                            val thumbnailUrl = manga.manga.thumbnail_url
                            manga.manga.copyFrom(networkManga)
                            // Keep borrowed covers permanent during a refresh: do not silently
                            // replace a valid borrowed cover with the title's own source cover.
                            if (borrowedCover && coverFinder.hasValidCover(manga.manga)) {
                                manga.manga.thumbnail_url = oldThumbnailUrl
                                manga.manga.cover_origin = oldCoverOrigin
                            } else if (!networkManga.thumbnail_url.isNullOrBlank() && !coverFinder.hasCustomCover(manga.manga)) {
                                manga.manga.cover_origin = CoverOrigins.SOURCE
                            }
                            manga.manga.initialized = true
                            val request: ImageRequest =
                                if (thumbnailUrl != manga.manga.thumbnail_url) {
                                    // load new covers in background
                                    ImageRequest.Builder(context).data(manga.manga.cover())
                                        .memoryCachePolicy(CachePolicy.DISABLED).build()
                                } else {
                                    ImageRequest.Builder(context).data(manga.manga.cover())
                                        .memoryCachePolicy(CachePolicy.DISABLED)
                                        .diskCachePolicy(CachePolicy.WRITE_ONLY)
                                        .build()
                                }
                            context.imageLoader.execute(request)
                            updateManga.await(manga.manga.toMangaUpdate())
                        }
                    }
                  }
                } finally {
                    if (host != null) CloudflareBackgroundRequests.end(host)
                }
            }
        }
        asyncList.awaitAll()
        notifier.cancelProgressNotification()
    }

    /**
     * Method that updates the metadata of the connected tracking services. It's called in a
     * background thread, so it's safe to do heavy operations or network calls here.
     */
    private suspend fun updateTrackings(mangaToUpdate: List<LibraryManga>) {
        // Initialize the variables holding the progress of the updates.
        var count = 0

        val loggedServices = trackManager.services.filter { it.isLogged }

        mangaToUpdate.forEach { manga ->
            notifier.showProgressNotification(manga.manga, count++, mangaToUpdate.size)

            val tracks = getTrack.awaitAllByMangaId(manga.manga.id!!)

            tracks.forEach { track ->
                val service = trackManager.getService(track.sync_id)
                if (service != null && service in loggedServices) {
                    try {
                        val newTrack = service.refresh(track)
                        insertTrack.await(newTrack)

                        syncChaptersWithTrackServiceTwoWay(getChapter.awaitAll(manga.manga.id!!, false), track, service)
                    } catch (e: Exception) {
                        Logger.e(e)
                    }
                }
            }
        }
        notifier.cancelProgressNotification()
    }

    private suspend fun finishUpdates(wasStopped: Boolean = false) {
        if (!wasStopped && !isStopped) {
            extraDeferredJobs.awaitAll()
        }
        if (newUpdates.isNotEmpty()) {
            notifier.showResultNotification(newUpdates)
            if (!wasStopped && preferences.refreshCoversToo().get() && !isStopped) {
                // Chapter-list-only refresh: never fetch details or covers here.
                notifier.cancelProgressNotification()
                if (downloadNew && hasDownloads) {
                    DownloadJob.start(context, runExtensionUpdatesAfter)
                    runExtensionUpdatesAfter = false
                }
            } else if (downloadNew && hasDownloads) {
                DownloadJob.start(applicationContext, runExtensionUpdatesAfter)
                runExtensionUpdatesAfter = false
            }
        }
        val newChaptersCount = newUpdates.size
        newUpdates.clear()
        val importedCount = importedChapterListsCount.get()
        if (importedCount > 0) {
            Logger.i { "Library update: imported chapter lists for $importedCount titles (not new)" }
        }
        val updateErrorEntries = mutableListOf<UpdateErrorStore.Entry>()
        skippedUpdates.forEach { (manga, reason) ->
            updateErrorEntries.add(
                UpdateErrorStore.Entry(
                    mangaId = manga.id,
                    title = manga.title,
                    sourceName = sourceManager.get(manga.source)?.name ?: manga.source.toString(),
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    publicUrl = null,
                    cause = if (reason == "Not on source anymore") UpdateErrorStore.Cause.REMOVED else UpdateErrorStore.Cause.APP,
                    message = reason,
                ),
            )
        }
        failedUpdates.forEach { (manga, message) ->
            val msg = message.orEmpty()
            val cause = when {
                msg.contains("404") || msg.contains("410") || msg.contains("no_book", ignoreCase = true) || msg.contains("no book", ignoreCase = true) -> UpdateErrorStore.Cause.REMOVED
                msg.contains("resolve host", ignoreCase = true) || msg.contains("UnknownHost", ignoreCase = true) || msg.contains("Cloudflare", ignoreCase = true) -> UpdateErrorStore.Cause.SOURCE
                msg.contains("timeout", ignoreCase = true) || msg.contains("522") || msg.contains("connection closed", ignoreCase = true) -> UpdateErrorStore.Cause.NETWORK
                else -> UpdateErrorStore.Cause.APP
            }
            updateErrorEntries.add(
                UpdateErrorStore.Entry(
                    mangaId = manga.id,
                    title = manga.title,
                    sourceName = sourceManager.get(manga.source)?.name ?: manga.source.toString(),
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    publicUrl = null,
                    cause = cause,
                    message = message,
                ),
            )
        }
        sourceFailureCounts.forEach { (sourceId, count) ->
            if (count >= 3) {
                updateErrorEntries.add(
                    UpdateErrorStore.Entry(
                        mangaId = null,
                        title = sourceManager.get(sourceId)?.name ?: sourceId.toString(),
                        sourceName = sourceManager.get(sourceId)?.name ?: sourceId.toString(),
                        sourceId = sourceId,
                        mangaUrl = null,
                        publicUrl = null,
                        cause = UpdateErrorStore.Cause.SOURCE,
                        message = "Source not working right now",
                    ),
                )
            }
        }
        UpdateErrorStore.set(updateErrorEntries)
        val isManualRun = tags.contains(WORK_NAME_MANUAL)

        // Build and persist the per-run report used by the result screen.
        val failures = failedUpdates.map { (manga, message) ->
            LibraryUpdateReport.Failure(
                title = manga.title,
                sourceId = manga.source,
                sourceName = sourceManager.get(manga.source)?.name ?: manga.source.toString(),
                mangaUrl = manga.url,
                publicUrl = null,
                message = message ?: "error",
            )
        }
        val groups = failedUpdates.entries.groupBy { it.key.source }.map { (sourceId, list) ->
            val total = sourceVisitedCounts[sourceId] ?: list.size
            val failed = list.size
            val cause = LibraryUpdateReport.shortCause(list.firstOrNull()?.value)
            LibraryUpdateReport.SourceGroup(
                sourceId = sourceId,
                sourceName = sourceManager.get(sourceId)?.name ?: sourceId.toString(),
                failed = failed,
                total = total,
                message = cause,
                collapsed = total > 0 && failed * 2 > total,
            )
        }.sortedByDescending { it.failed }
        val captchaTitles = captchaUpdates.keys.map { it.title }
        val failedCount = failedUpdates.size
        val run = LibraryUpdateReport.Run(
            checked = mangaToUpdate.size,
            newChapters = newChaptersCount,
            noChange = (mangaToUpdate.size - newChaptersCount - failedCount - notCheckedCount.get()).coerceAtLeast(0),
            coverFixed = coverFixedCount.get(),
            coverExpressOwn = coverExpressResult?.own ?: 0,
            coverExpressOther = coverExpressResult?.other ?: 0,
            coverExpressMissing = coverExpressResult?.missing ?: 0,
            failed = failedCount,
            notChecked = notCheckedCount.get(),
            needsCaptcha = captchaUpdates.size,
            captchaTitles = captchaTitles,
            failures = failures,
            sourceGroups = groups,
            timestamp = System.currentTimeMillis(),
            cancelled = wasStopped || isStopped,
        )
        LibraryUpdateReport.saveRun(context, run)

        if (isManualRun) {
            if (Notifications.isNotificationChannelEnabled(context, Notifications.CHANNEL_LIBRARY_ERROR)) {
                notifier.showUpdateSummaryNotification(run)
            }
        } else {
            if (skippedUpdates.isNotEmpty() && Notifications.isNotificationChannelEnabled(context, Notifications.CHANNEL_LIBRARY_SKIPPED)) {
                val skippedFile = writeErrorFile(
                    skippedUpdates,
                    "skipped",
                    context.getString(MR.strings.learn_why) + " - " + LibraryUpdateNotifier.HELP_SKIPPED_URL,
                ).getUriCompat(context)
                notifier.showUpdateSkippedNotification(skippedUpdates.map { it.key.title }, skippedFile)
            }
            if (failedUpdates.isNotEmpty() && Notifications.isNotificationChannelEnabled(context, Notifications.CHANNEL_LIBRARY_ERROR)) {
                val errorFile = writeErrorFile(failedUpdates).getUriCompat(context)
                notifier.showUpdateErrorNotification(failedUpdates.map { it.key.title }, errorFile)
            }
        }
        mangaShortcutManager.updateShortcuts(context)
        mangaToUpdateMap.keys.forEach { sourceId ->
            val failed = sourceFailureCounts[sourceId] ?: 0
            val total = sourceVisitedCounts[sourceId] ?: 0
            val captcha = captchaUpdates.keys.count { it.source == sourceId }
            val needsAttention = captcha > 0 || (failed >= 3 && total > 0 && failed * 2 > total)
            val message = when {
                captcha > 0 -> "$captcha titles need a captcha check. ${eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker.PAUSED_MESSAGE}"
                needsAttention -> "$failed of $total failed, ${LibraryUpdateReport.shortCause(failedUpdates.entries.firstOrNull { it.key.source == sourceId }?.value)}"
                else -> null
            }
            eu.kanade.tachiyomi.source.kotatsu.SourceHealthStore.setUnhealthy(
                context,
                sourceId,
                needsAttention,
                message,
            )
        }
        failedUpdates.clear()
        captchaUpdates.clear()
        notifier.cancelProgressNotification()
        if (runExtensionUpdatesAfter && !DownloadJob.isRunning(context)) {
            runExtensionUpdatesAfter = false
        }
    }

    private fun sourceHost(sourceId: Long): String? {
        val source = sourceManager.get(sourceId) as? HttpSource ?: return null
        return runCatching { java.net.URL(source.baseUrl).host }.getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun checkIfMassiveUpdate() {
        val largestSourceSize = mangaToUpdate
            .groupBy { it.manga.source }
            .filterKeys { sourceManager.get(it) !is UnmeteredSource }
            .maxOfOrNull { it.value.size } ?: 0
        if (largestSourceSize > MANGA_PER_SOURCE_QUEUE_WARNING_THRESHOLD) {
            notifier.showQueueSizeWarningNotification()
        }
    }

    private suspend fun updateMangaInSource(source: Long): Boolean {
        val list = mangaToUpdateMap[source] ?: return false
        if (list.isEmpty()) return false
        var count = 0
        var hasDownloads = false
        var retried = false
        val sourceObj = sourceManager.get(source) as? CatalogueSource ?: return false
        val sourceHost = (sourceObj as? eu.kanade.tachiyomi.source.online.HttpSource)?.baseUrl
            ?.let { runCatching { java.net.URL(it).host }.getOrNull() }
        while (true) {
            // Circuit breaker: if this host is paused for captcha, skip its remaining titles.
            if (sourceHost != null && eu.kanade.tachiyomi.network.CloudflareHostBreaker.isPaused(sourceHost)) {
                for (i in count until list.size) {
                    val m = list[i]
                    if (isRemovedManga(m.manga.id)) continue
                    captchaUpdates[m.manga] = eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker.PAUSED_MESSAGE
                    LibraryUpdateReport.record(m.manga.title, "needs captcha")
                }
                eu.kanade.tachiyomi.source.kotatsu.SourceHealthStore.setUnhealthy(
                    context,
                    source,
                    true,
                    eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker.PAUSED_MESSAGE,
                )
                break
            }
            if (count >= list.size) {
                // If a Cloudflare/403 check was seen, retry the failed titles of this source once.
                if (!retried && source in cloudflareSources) {
                    retried = true
                    val failedHere = list.filter { it.manga in failedUpdates }
                    if (failedHere.isNotEmpty()) {
                        failedHere.forEach { failed ->
                            failedUpdates.remove(failed.manga)
                            sourceFailureCounts[source] = (sourceFailureCounts[source] ?: 0) - 1
                            sourceVisitedCounts[source] = ((sourceVisitedCounts[source] ?: 1) - 1).coerceAtLeast(0)
                            if (updateMangaChapters(
                                    failed,
                                    this.count.andIncrement,
                                    sourceObj,
                                    failed.manga.shouldDownloadNewChapters(preferences),
                                )
                            ) {
                                hasDownloads = true
                            }
                            sendUpdate(failed.manga.id)
                        }
                        continue
                    }
                }
                break
            }
            // Circuit breaker: stop this source for the run once it keeps failing.
            if (circuitBreaker.state(source).paused || circuitBreaker.state(source).stopped) {
                for (i in count until list.size) {
                    val m = list[i]
                    if (isRemovedManga(m.manga.id)) continue
                    notCheckedCount.incrementAndGet()
                    sourceNotCheckedCounts[source] = (sourceNotCheckedCounts[source] ?: 0) + 1
                    LibraryUpdateReport.record(m.manga.title, "not checked: source paused")
                }
                circuitBreaker.markStopped(source)
                break
            }
            val manga = list[count]
            if (isRemovedManga(manga.manga.id)) {
                skippedUpdates[manga.manga] = "Not on source anymore"
                LibraryUpdateReport.record(manga.manga.title, "skipped: not on source anymore")
                count++
                continue
            }
            val shouldDownload = manga.manga.shouldDownloadNewChapters(preferences)
            val failedBefore = failedUpdates.size
            if (updateMangaChapters(manga, this.count.andIncrement, sourceObj, shouldDownload)) {
                hasDownloads = true
            }
            if (manga.manga in failedUpdates && failedUpdates.size > failedBefore) {
                val paused = circuitBreaker.recordFailure(source, failedUpdates[manga.manga])
                if (paused) circuitBreaker.markStopped(source)
            } else {
                circuitBreaker.recordSuccess(source)
                sourceFailureCounts[source] = 0
                sourceLastFailureAt.remove(source)
            }
            // Recompute unread counts and update the grid for this title.
            sendUpdate(manga.manga.id)
            count++
        }
        mangaToUpdateMap[source] = emptyList()
        return hasDownloads
    }

    private suspend fun updateMangaChapters(
        manga: LibraryManga,
        progress: Int,
        source: CatalogueSource,
        shouldDownload: Boolean,
    ): Boolean = coroutineScope {
        try {
            var hasDownloads = false
            ensureActive()
            sourceVisitedCounts[manga.manga.source] = (sourceVisitedCounts[manga.manga.source] ?: 0) + 1
            notifier.showProgressNotification(manga.manga, progress, mangaToUpdate.size, source.name)
            // Repair titles that have no public URL: search the source by title and relink.
            if (manga.manga.url.isNullOrBlank()) {
                val normalizedTitle = normalizeTitle(manga.manga.title)
                val results = runCatching { source.getSearchManga(1, manga.manga.title, FilterList()).mangas }.getOrNull().orEmpty()
                val matches = results.filter { normalizeTitle(it.title) == normalizedTitle }
                if (matches.size == 1) {
                    manga.manga.url = matches.first().url
                    updateManga.await(manga.manga.toMangaUpdate())
                }
            }
            var fetchedChapters: List<SChapter> = emptyList()
            var lastError: Throwable? = null
            repeat(2) { attempt ->
                try {
                    fetchedChapters = source.getMangaUpdate(
                        manga = manga.manga.copy(),
                        chapters = getChapter.awaitAll(manga.manga.id!!, false),
                        fetchDetails = false,
                        fetchChapters = true,
                    ).chapters
                    lastError = null
                    return@repeat
                } catch (e: Throwable) {
                    lastError = e
                    val msg = e.message.orEmpty()
                    val retryable = msg.contains("timeout", ignoreCase = true) ||
                        msg.contains("connection closed", ignoreCase = true) ||
                        msg.contains("522") ||
                        msg.contains("resolve host", ignoreCase = true) ||
                        msg.contains("UnknownHost", ignoreCase = true) ||
                        msg.contains("Unable to resolve", ignoreCase = true)
                    if (attempt == 0 && retryable) {
                        kotlinx.coroutines.delay(1500)
                    } else {
                        throw e
                    }
                }
            }
            if (lastError != null) throw lastError!!

            // A successful fetch clears any "source unavailable" flag for this title.
            manga.manga.id?.let { id ->
                removedMangaPrefs.edit()
                    .remove("dead_count_$id")
                    .remove("source_unavailable_since_$id")
                    .remove("source_unavailable_reason_$id")
                    .apply()
            }

            // Chapter-list-only refresh: do not fetch covers or extra data here.
            // Cheap cover re-check during refresh (cap 30, healthy source only).
            // Disabled by default to keep library refresh light on data; covers are
            // still loaded and cached on demand by the library UI.
            // runCatching { tryRefreshCoverOnUpdate(manga, source) }

            if (fetchedChapters.isNotEmpty()) {
                val syncResult = syncChaptersWithSource(fetchedChapters, manga.manga, source)
                val newChaptersAdded = syncResult.added
                val newChaptersRemoved = syncResult.removed
                // A first import (restore / empty library) is NOT a batch of new
                // chapters: keep the chapters in the DB but do not notify, do not
                // auto-download, and do not count them in "new chapters".
                if (syncResult.wasInitialImport) {
                    importedChapterListsCount.incrementAndGet()
                    LibraryUpdateReport.record(
                        title = manga.manga.title,
                        result = "initial import (${newChaptersAdded.size} chapters)",
                    )
                    Logger.d { "LibraryUpdate: ${manga.manga.title} initial import of ${newChaptersAdded.size} chapters (not new)" }
                } else {
                    if (newChaptersAdded.isNotEmpty()) {
                        if (shouldDownload) {
                            downloadChapters(
                                manga.manga,
                                newChaptersAdded.sortedBy { it.chapter_number },
                            )
                            hasDownloads = true
                        }
                        newUpdates[manga] =
                            newChaptersAdded.sortedBy { it.chapter_number }.toTypedArray()
                    }
                    LibraryUpdateReport.record(
                        title = manga.manga.title,
                        result = "new chapters ${newChaptersAdded.size}",
                    )
                }
                if (deleteRemoved && newChaptersRemoved.isNotEmpty()) {
                    val removedChapters = newChaptersRemoved.filter {
                        downloadManager.isChapterDownloaded(it, manga.manga) &&
                            newChaptersAdded.none { newChapter ->
                                newChapter.chapter_number == it.chapter_number && it.scanlator.isNullOrBlank()
                            }
                    }
                    if (removedChapters.isNotEmpty()) {
                        downloadManager.deleteChapters(removedChapters, manga.manga, source)
                    }
                }
                if (newChaptersAdded.size + newChaptersRemoved.size > 0) {
                    sendUpdate(manga.manga.id)
                }
            }
            LibraryScanStateStore.markOk(context, manga.manga.id)
            return@coroutineScope hasDownloads
        } catch (e: Exception) {
            if (e !is CancellationException) {
                LibraryScanStateStore.markFailed(context, manga.manga.id, e.message)
                val earlyMsg = e.message.orEmpty()
                // A paused Cloudflare host is not a failure; count it as "Needs captcha".
                if (earlyMsg.contains(eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker.PAUSED_MESSAGE, ignoreCase = true)) {
                    captchaUpdates[manga.manga] = e.message
                    LibraryUpdateReport.record(manga.manga.title, "needs captcha")
                    eu.kanade.tachiyomi.source.kotatsu.SourceHealthStore.setUnhealthy(
                        context,
                        manga.manga.source,
                        true,
                        eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker.PAUSED_MESSAGE,
                    )
                    return@coroutineScope false
                }
                // Chapter-list-only refresh: do not fetch covers or extra data here.
                failedUpdates[manga.manga] = e.message
                LibraryUpdateReport.record(manga.manga.title, "error: ${e.message}")
                sourceFailureCounts[manga.manga.source] = (sourceFailureCounts[manga.manga.source] ?: 0) + 1
                sourceLastFailureAt[manga.manga.source] = System.currentTimeMillis()
                val msg = e.message.orEmpty()
                if (msg.contains("403") || msg.contains("Cloudflare", ignoreCase = true) ||
                    msg.contains("cf-mitigated", ignoreCase = true) || msg.contains("Just a moment", ignoreCase = true)
                ) {
                    cloudflareSources.add(manga.manga.source)
                }
                // Log the first 3 failures of each source in detail, including DNS resolution
                // so IPv6-only failures can be told apart from real blocking.
                val logCount = sourceFailureLogCounts[manga.manga.source] ?: 0
                if (logCount < 3) {
                    sourceFailureLogCounts[manga.manga.source] = logCount + 1
                    val detail = msg.take(200)
                    val host = runCatching { java.net.URL((source as? eu.kanade.tachiyomi.source.online.HttpSource)?.baseUrl ?: "").host }.getOrNull()
                    val ips = host?.let { h ->
                        runCatching { java.net.InetAddress.getAllByName(h).joinToString(",") { it.hostAddress ?: "?" } }.getOrNull()
                    } ?: "?"
                    val rootOk = host?.let { h ->
                        runCatching {
                            val conn = java.net.URL("https://$h/").openConnection() as java.net.HttpURLConnection
                            conn.connectTimeout = 5000
                            conn.readTimeout = 5000
                            conn.responseCode in 200..399
                        }.getOrDefault(false)
                    } ?: false
                    Logger.e {
                        "Library update failure source=${source.name} url=${manga.manga.url} " +
                            "class=${e::class.qualifiedName} cause=${e.cause?.let { it::class.simpleName + ": " + it.message } ?: "none"} " +
                            "host=$host ips=$ips rootOk=$rootOk http=${LibraryUpdateReport.shortCause(msg)} body=$detail"
                    }
                }
                handleDeadManga(manga, source, e)
                Logger.e { "Failed updating: ${manga.manga.title}: $e" }
            }
            return@coroutineScope false
        }
    }

    /**
     * Local cover check only. A valid cover is left alone. A missing or invalid
     * cover is recorded for manual recovery; no network search happens here.
     */
    private suspend fun repairCoverIfNeeded(manga: LibraryManga, source: CatalogueSource): Boolean {
        if (manga.manga.isLocal()) return false
        if (coverFinder.hasCustomCover(manga.manga)) return false
        if (coverFinder.hasValidCover(manga.manga)) return false
        val id = manga.manga.id
        if (id != null) {
            runCatching { coverFinder.scheduleRetry(id) }
            // The title joins the recovery queue; one coordinator searches it.
            runCatching { eu.kanade.tachiyomi.data.cover.CoverRecoveryQueue.from(context).enqueue(id) }
        }
        return false
    }

    /**
     * Cheap cover re-check during a library refresh. Only titles that went through the
     * restore fill are considered. At most [CoverTitleStateRules.REFRESH_CAP] per refresh,
     * only when the source is healthy. One attempt from the already-fetched cover URL,
     * then at most one cheap public lookup. No UI noise on miss.
     */
    private suspend fun tryRefreshCoverOnUpdate(manga: LibraryManga, source: CatalogueSource) {
        val id = manga.manga.id ?: return
        if (manga.manga.isLocal()) return
        if (coverFinder.hasCustomCover(manga.manga)) return
        if (coverFinder.hasValidCover(manga.manga)) {
            // Already has a valid cover: nothing to do, clear miss state.
            return
        }
        val state = coverTitleStateStore.get(id)
        if (!CoverTitleStateRules.shouldRecheckOnRefresh(
                restoreFillDone = state.restoreFillDone,
                missAttempts = state.missAttempts,
                lastCheckedAt = state.checkedAt,
                now = System.currentTimeMillis(),
                hasValidCover = false,
            )
        ) return
        // Cap per refresh.
        if (coverRefreshCount.get() >= CoverTitleStateRules.REFRESH_CAP) return
        // Only when source is healthy (not paused/stopped by circuit breaker).
        val sourceId = source.id
        val cb = circuitBreaker.state(sourceId)
        if (cb.paused || cb.stopped) return
        // Source health: also skip if marked unhealthy/down.
        if (eu.kanade.tachiyomi.source.kotatsu.SourceHealthStore.isUnhealthy(context, sourceId)) return
        coverRefreshCount.incrementAndGet()
        var found = false
        var failReason = ""
        var failStep = ""
        // Attempt 1: original source cover URL already fetched during this refresh.
        val url = manga.manga.thumbnail_url
        val httpSource = source as? eu.kanade.tachiyomi.source.online.HttpSource
        if (!url.isNullOrBlank()) {
            val fetchRes = runCatching { coverFinder.imageFetcher.fetchFromSource(httpSource, url) }.getOrNull()
            val loaded = fetchRes?.loaded
            if (loaded == null) {
                failReason = fetchRes?.detail ?: fetchRes?.failure?.name ?: "source fetch failed"
                failStep = "own source"
            }
            if (loaded != null) {
                val file = runCatching { coverFinder.imageFetcher.save(loaded, url) }.getOrNull()
                if (file != null && file.exists()) {
                    manga.manga.cover_origin = eu.kanade.tachiyomi.data.cover.CoverOrigins.SOURCE
                    manga.manga.cover_last_modified = System.currentTimeMillis()
                    runCatching {
                        updateManga.await(
                            MangaUpdate(
                                id = id,
                                thumbnailUrl = url,
                                coverLastModified = manga.manga.cover_last_modified,
                                coverOrigin = eu.kanade.tachiyomi.data.cover.CoverOrigins.SOURCE,
                                coverScore = 1.0,
                            ),
                        )
                    }
                    found = true
                    coverFixedCount.incrementAndGet()
                    runCatching { eu.kanade.tachiyomi.data.library.LibraryUpdateJob.updateMutableFlow.tryEmit(id) }
                }
            }
        }
        // Attempt 2: at most one cheap public lookup.
        if (!found) {
            val candidate = runCatching { coverFinder.cheapPublicCover(manga.manga) }.getOrNull()
            if (candidate == null) { failReason = "no public candidate"; failStep = "public DB" }
            if (candidate != null) {
                val loaded = runCatching { coverFinder.imageFetcher.fetchExternal(candidate.url).loaded }.getOrNull()
                if (loaded != null) {
                    val file = runCatching { coverFinder.imageFetcher.save(loaded, candidate.url) }.getOrNull()
                    if (file != null && file.exists()) {
                        manga.manga.thumbnail_url = candidate.url
                        manga.manga.cover_origin = candidate.origin
                        manga.manga.cover_last_modified = System.currentTimeMillis()
                        runCatching {
                            updateManga.await(
                                MangaUpdate(
                                    id = id,
                                    thumbnailUrl = candidate.url,
                                    coverLastModified = manga.manga.cover_last_modified,
                                    coverOrigin = candidate.origin,
                                    coverScore = candidate.score,
                                ),
                            )
                        }
                        found = true
                        coverFixedCount.incrementAndGet()
                        runCatching { eu.kanade.tachiyomi.data.library.LibraryUpdateJob.updateMutableFlow.tryEmit(id) }
                    }
                }
            }
        }
        coverTitleStateStore.recordAttempt(id, found, error = if (found) "" else failReason, step = if (found) "" else failStep)
    }

    private suspend fun handleDeadManga(
        manga: LibraryManga,
        source: CatalogueSource,
        error: Throwable,
    ) {
        val message = error.message.orEmpty()
        val dead = message.contains("404") || message.contains("410") || message.contains("no_book", ignoreCase = true) || message.contains("no book", ignoreCase = true)
        if (!dead) return
        val id = manga.manga.id ?: return
        val countKey = "dead_count_$id"
        val count = removedMangaPrefs.getInt(countKey, 0) + 1
        removedMangaPrefs.edit().putInt(countKey, count).apply()
        if (count < 2) return
        // Try one same-source relink before marking as removed.
        val normalizedTitle = normalizeTitle(manga.manga.title)
        val results = try {
            source.getSearchManga(1, manga.manga.title, FilterList()).mangas
        } catch (e: Exception) {
            emptyList()
        }
        val matches = results.filter { normalizeTitle(it.title) == normalizedTitle }
        if (matches.size == 1) {
            manga.manga.url = matches.first().url
            updateManga.await(manga.manga.toMangaUpdate())
            removedMangaPrefs.edit().remove(countKey).apply()
            Logger.i { "Relinked ${manga.manga.title} to ${matches.first().url}" }
        } else {
            val reason = when {
                message.contains("410") -> "410"
                message.contains("404") -> "404"
                message.contains("no_book", ignoreCase = true) || message.contains("no book", ignoreCase = true) -> "no chapters"
                else -> "site changed"
            }
            removedMangaPrefs.edit()
                .putLong("source_unavailable_since_$id", System.currentTimeMillis())
                .putString("source_unavailable_reason_$id", reason)
                .remove("dead_count_$id")
                .apply()
        }
    }

    private fun normalizeTitle(title: String): String =
        title.lowercase().replace(Regex("[^\\p{Alnum}꞉]"), "")

    private fun downloadChapters(manga: Manga, chapters: List<Chapter>) {
        // We don't want to start downloading while the library is updating, because websites
        // may don't like it and they could ban the user.
        downloadManager.downloadChapters(manga, chapters, false)
    }

    private fun filterMangaToUpdate(mangaToAdd: List<LibraryManga>): List<LibraryManga> {
        val restrictions = preferences.libraryUpdateMangaRestriction().get()
        val isAuto = tags.contains(WORK_NAME_AUTO)
        val isManual = tags.contains(WORK_NAME_MANUAL)
        val onlyCaughtUp = inputData.getBoolean(KEY_ONLY_CAUGHT_UP, false)
        val candidates = mangaToAdd.mapIndexed { index, manga ->
            LibraryUpdateCandidate(
                index = index,
                isLocal = manga.manga.isLocal(),
                isCompleted = manga.manga.status == SManga.COMPLETED,
                unread = manga.unread,
                totalChapters = manga.totalChapters,
                hasRead = manga.hasRead,
                alwaysUpdate = manga.manga.update_strategy == UpdateStrategy.ALWAYS_UPDATE,
            )
        }
        val result = LibraryUpdateRules.filter(
            candidates = candidates,
            restrictions = restrictions,
            isAuto = isAuto,
            isManual = isManual,
            onlyCaughtUp = onlyCaughtUp,
        )
        result.skipped.forEach { (candidate, reason) ->
            val manga = mangaToAdd[candidate.index]
            val (reasonText, reasonName) = when (reason) {
                LibraryUpdateSkipReason.COMPLETED ->
                    context.getString(MR.strings.skipped_reason_completed) to "completed"
                LibraryUpdateSkipReason.HAS_UNREAD ->
                    context.getString(MR.strings.skipped_reason_not_caught_up) to "has unread"
                LibraryUpdateSkipReason.NOT_STARTED ->
                    context.getString(MR.strings.skipped_reason_not_started) to "not started"
                LibraryUpdateSkipReason.NOT_ALWAYS_UPDATE ->
                    context.getString(MR.strings.skipped_reason_not_always_update) to "not always update"
            }
            skippedUpdates[manga.manga] = reasonText
            LibraryUpdateReport.record(manga.manga.title, "skipped: $reasonName")
        }
        return result.toUpdate.map { mangaToAdd[it.index] }
    }

    private suspend fun getMangaToUpdate(): List<LibraryManga> {
        val categoryId = inputData.getInt(KEY_CATEGORY, -1)
        return getMangaToUpdate(categoryId)
    }

    /**
     * Returns the list of manga to be updated.
     *
     * @param categoryId the category to update
     * @return a list of manga to update
     */
    private suspend fun getMangaToUpdate(categoryId: Int): List<LibraryManga> {
        val libraryManga = getLibraryManga.await()

        val listToUpdate = if (categoryId != -1) {
            categoryIds.add(categoryId)
            libraryManga.filter { it.category == categoryId }
        } else {
            val categoriesToUpdate =
                preferences.libraryUpdateCategories().get().map(String::toInt)
            if (categoriesToUpdate.isNotEmpty()) {
                categoryIds.addAll(categoriesToUpdate)
                libraryManga.filter { it.category in categoriesToUpdate }.distinctBy { it.manga.id }
            } else {
                categoryIds.addAll(getCategories.await().mapNotNull { it.id } + 0)
                libraryManga.distinctBy { it.manga.id }
            }
        }

        val categoriesToExclude =
            preferences.libraryUpdateCategoriesExclude().get().map(String::toInt)
        val listToExclude = if (categoriesToExclude.isNotEmpty() && categoryId == -1) {
            libraryManga.filter { it.category in categoriesToExclude }.toSet()
        } else {
            emptySet()
        }

        return listToUpdate.minus(listToExclude)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notifier.progressNotificationBuilder.build()
        val id = Notifications.ID_LIBRARY_PROGRESS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    /**
     * Writes basic file of update errors to cache dir.
     */
    private fun writeErrorFile(errors: Map<Manga, String?>, fileName: String = "errors", additionalInfo: String? = null): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("mangetsu_update_$fileName.txt")
                file.bufferedWriter().use { out ->
                    additionalInfo?.let { out.write("$it\n\n") }
                    // Error file format:
                    // ! Error
                    //   # Source
                    //     - Manga
                    errors.toList().groupBy({ it.second }, { it.first }).forEach { (error, mangas) ->
                        out.write("! ${error}\n")
                        mangas.groupBy { it.source }.forEach { (srcId, mangas) ->
                            val source = sourceManager.getOrStub(srcId)
                            out.write("  # $source\n")
                            mangas.forEach {
                                out.write("    - ${it.title}\n")
                            }
                        }
                    }
                }
                return file
            }
        } catch (e: Exception) {
            // Empty
        }
        return File("")
    }

    private fun addMangaToQueue(categoryId: Int, manga: List<LibraryManga>) {
        val mangas = filterMangaToUpdate(manga).sortedBy { it.manga.title }
        categoryIds.add(categoryId)
        addManga(mangas)
    }

    private fun addCategory(categoryId: Int) {
        val mangas = filterMangaToUpdate(runBlocking { getMangaToUpdate(categoryId) }).sortedBy { it.manga.title }
        categoryIds.add(categoryId)
        addManga(mangas)
    }

    private fun addManga(mangaToAdd: List<LibraryManga>) {
        val distinctManga = mangaToAdd.filter { it !in mangaToUpdate }
        mangaToUpdate.addAll(distinctManga)
        checkIfMassiveUpdate()
        distinctManga.groupBy { it.manga.source }.forEach {
            // if added queue items is a new source not in the async list or an async list has
            // finished running
            if (mangaToUpdateMap[it.key].isNullOrEmpty()) {
                mangaToUpdateMap[it.key] = it.value
                extraScope.launch {
                    extraDeferredJobs.add(
                        async(Dispatchers.IO) {
                            val hasDLs = try {
                                requestSemaphore.withPermit { updateMangaInSource(it.key) }
                            } catch (e: Exception) {
                                false
                            }
                            if (!hasDownloads) {
                                hasDownloads = hasDLs
                            }
                        },
                    )
                }
            } else {
                val list = mangaToUpdateMap[it.key] ?: emptyList()
                mangaToUpdateMap[it.key] = (list + it.value)
            }
        }
    }

    enum class Target {

        CHAPTERS, // Manga chapters

        DETAILS, // Manga metadata

        TRACKING, // Tracking metadata
    }

    companion object {
        private const val TAG = "LibraryUpdate"
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"

        private const val ERROR_LOG_HELP_URL = "https://tachiyomi.org/help/guides/troubleshooting"

        private const val MANGA_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 60

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"
        const val STARTING_UPDATE_SOURCE = -5L

        /**
         * Key that defines what should be updated.
         */
        private const val KEY_TARGET = "target"

        private const val KEY_MANGAS = "mangas"
        private const val KEY_ONLY_CAUGHT_UP = "only_caught_up"
        private const val KEY_SOURCE = "source"

        private var instance: WeakReference<LibraryUpdateJob>? = null

        private var extraManga = emptyList<Long>()

        val updateMutableFlow = MutableSharedFlow<Long?>(
            extraBufferCapacity = 10,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val updateFlow = updateMutableFlow.asSharedFlow()

        private var runExtensionUpdatesAfter = false

        fun runExtensionUpdatesAfterJob() { runExtensionUpdatesAfter = true }

        fun setupTask(context: Context, prefInterval: Int? = null) {
            val preferences = Injekt.get<PreferencesHelper>()
            val interval = prefInterval ?: preferences.libraryUpdateInterval().get()
            if (interval > 0) {
                val restrictions = preferences.libraryUpdateDeviceRestriction().get()

                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresCharging(DEVICE_CHARGING in restrictions)
                    .setRequiresBatteryNotLow(DEVICE_BATTERY_NOT_LOW in restrictions)
                    .build()

                val request = PeriodicWorkRequestBuilder<LibraryUpdateJob>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .build()

                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                    request,
                )
            } else {
                WorkManager.getInstance(context).cancelAllWorkByTag(WORK_NAME_AUTO)
            }
        }

        fun cancelAllWorks(context: Context) {
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
        }

        fun isRunningFlow(context: Context): Flow<Boolean> {
            return WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { list ->
                list.any { it.state == WorkInfo.State.RUNNING }
            }
        }

        fun isRunning(context: Context): Boolean {
            val list = WorkManager.getInstance(context).getWorkInfosByTag(TAG).get()
            return list.any { it.state == WorkInfo.State.RUNNING }
        }

        fun categoryInQueue(id: Int?) = instance?.get()?.categoryIds?.contains(id) ?: false

        fun startNow(
            context: Context,
            category: Category? = null,
            target: Target = Target.CHAPTERS,
            mangaToUse: List<LibraryManga>? = null,
            onlyCaughtUp: Boolean = false,
            sourceId: Long? = null,
        ): Boolean {
            if (isRunning(context)) {
                if (target == Target.CHAPTERS) {
                    category?.id?.let {
                        if (mangaToUse != null) {
                            instance?.get()?.addMangaToQueue(it, mangaToUse)
                        } else {
                            instance?.get()?.addCategory(it)
                        }
                    }
                }
                // Already running either as a scheduled or manual job
                return false
            }

            val builder = Data.Builder()
            builder.putString(KEY_TARGET, target.name)
            if (onlyCaughtUp) builder.putBoolean(KEY_ONLY_CAUGHT_UP, true)
            if (sourceId != null) builder.putLong(KEY_SOURCE, sourceId)
            category?.id?.let { id ->
                builder.putInt(KEY_CATEGORY, id)
                if (mangaToUse != null) {
                    builder.putLongArray(
                        KEY_MANGAS,
                        mangaToUse.firstOrNull()?.manga?.id?.let { longArrayOf(it) } ?: longArrayOf(),
                    )
                    extraManga = mangaToUse.subList(1, mangaToUse.size).mapNotNull { it.manga.id }
                }
            }
            val inputData = builder.build()
            val request = OneTimeWorkRequestBuilder<LibraryUpdateJob>()
                .addTag(TAG)
                .addTag(WORK_NAME_MANUAL)
                .setInputData(inputData)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, request)

            return true
        }

        fun stop(context: Context) {
            val wm = WorkManager.getInstance(context)
            val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            wm.getWorkInfos(workQuery).get()
                // Should only return one work but just in case
                .forEach {
                    wm.cancelWorkById(it.id)

                    // Re-enqueue cancelled scheduled work
                    if (it.tags.contains(WORK_NAME_AUTO)) {
                        setupTask(context)
                    }
                }
        }
    }
}
