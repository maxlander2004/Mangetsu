package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuSourceResolver
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesBackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaBackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceBackupRestorer
import eu.kanade.tachiyomi.network.NoSolve
import eu.kanade.tachiyomi.util.BackupUtil
import eu.kanade.tachiyomi.util.RestoreTrace
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import yokai.i18n.MR
import yokai.util.lang.getString
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class BackupRestorer(
    val context: Context,
    val notifier: BackupNotifier,
    private val sourceManager: SourceManager = Injekt.get(),
    private val categoriesBackupRestorer: CategoriesBackupRestorer = CategoriesBackupRestorer(),
    private val mangaBackupRestorer: MangaBackupRestorer = MangaBackupRestorer(),
    private val preferenceBackupRestorer: PreferenceBackupRestorer = PreferenceBackupRestorer(context),
) {
    private var restoreAmount = 0
    private var restoreProgress = 0

    /** Last time the progress notification was updated, for throttling. */
    private var lastProgressNotify = 0L
    private var lastProgressPercent = -1

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    private val errors = mutableListOf<Pair<Date, String>>()
    private val restoreProblems = mutableListOf<String>()
    private val titleDurations = mutableListOf<Pair<Int, Long>>()
    private val skipTitles = mutableSetOf<Int>()

    suspend fun restore(uri: Uri, localFile: File? = null) {
        val startTime = System.currentTimeMillis()
        restoreProgress = 0
        lastProgressNotify = 0L
        lastProgressPercent = -1
        errors.clear()
        restoreProblems.clear()
        titleDurations.clear()
        skipTitles.clear()
        RestoreTrace.log(context, "restore start local=${localFile?.name} size=${localFile?.length()}")
        NoSolve.enterGlobal()
        try {
        val checkpointKey = localFile?.let { "${it.name}:${it.length()}:${it.lastModified()}" }
        performRestore(uri, localFile, checkpointKey)
        RestoreCheckpoint.clear(context)
        } finally {
            NoSolve.exitGlobal()
        }

        val endTime = System.currentTimeMillis()
        val time = endTime - startTime
        RestoreTrace.log(context, "restore titles done in ${time}ms, errors=${errors.size}")

        val logFile = writeErrorLog()

        val hasLog = errors.isNotEmpty() || KotatsuRestoreReport.allEntries().isNotEmpty()
        notifier.showRestoreComplete(time, errors.size, logFile.parent, logFile.name, hasLog)
        // Covers finish when Wi-Fi is available, if the user does not allow mobile data.
        val onMobile = runCatching {
            Injekt.get<yokai.domain.base.BasePreferences>().downloadCoversOnMobileData().get()
        }.getOrDefault(false)
        val onWifi = runCatching {
            context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetworkInfo?.type == android.net.ConnectivityManager.TYPE_WIFI
        }.getOrDefault(false)
        if (!onMobile && !onWifi) {
            runCatching {
                androidx.core.app.NotificationManagerCompat.from(context).notify(
                    9911,
                    androidx.core.app.NotificationCompat.Builder(context, eu.kanade.tachiyomi.data.notification.Notifications.CHANNEL_LIBRARY_PROGRESS)
                        .setContentTitle("Covers")
                        .setContentText("Covers will finish when Wi-Fi is available")
                        .setSmallIcon(eu.kanade.tachiyomi.R.drawable.ic_mangetsu_notification)
                        .setAutoCancel(true)
                        .build(),
                )
            }
        }
        // Follow-up work runs one step at a time after a delay, so three heavy jobs
        // never start together at the end of a restore.
        RestoreTrace.log(context, "scheduling post-restore work")
        runCatching { PostRestoreJob.start(context) }
        // Recompute the extension update badge from the actually installed extensions
        // so a stale count restored from a backup does not linger.
        runCatching { Injekt.get<ExtensionManager>().refreshInstalledExtensions() }
        RestoreTrace.log(context, "restore finished")
    }

    private suspend fun performRestore(uri: Uri, localFile: File?, checkpointKey: String?) {
        val backup = if (localFile != null && localFile.isFile) {
            BackupUtil.decodeBackup(context, localFile)
        } else {
            BackupUtil.decodeBackup(context, uri)
        }
        val total = backup.backupManga.size
        RestoreTrace.log(context, "decoded manga=$total categories=${backup.backupCategories.size}")

        backup.unmatchedEntries.forEach { addError("Not imported, no matching source: $it") }

        restoreAmount = total + 3 // +3 for categories, app prefs, source prefs

        sourceMapping = backup.backupSources.associate { it.sourceId to it.name }

        // Enable any Kotatsu parser referenced by this backup, even if the user had
        // disabled it, so restored manga keep their original source. One rebuild for all.
        sourceManager.enableKotatsuSources(sourceMapping.values)

        // Bridge Yokai/Tachiyomi source ids to Kotatsu parser sources when the original
        // source is not available locally, so imported manga can be read through Kotatsu.
        val extensionManager = runCatching { Injekt.get<ExtensionManager>() }.getOrNull()
        val resolver = KotatsuSourceResolver(
            installedSources = sourceManager.getCatalogueSources(),
            availableExtensions = runCatching { extensionManager?.availableExtensionsFlow?.value }.getOrNull().orEmpty(),
        )
        backup.backupManga.forEach { manga ->
            if (sourceManager.get(manga.source) == null) {
                val name = sourceMapping[manga.source].orEmpty()
                // Prefer a source with the same name: an installed extension or an
                // embedded Kotatsu parser, so a Tachiyomi manga keeps working here.
                val installed = sourceManager.findSourceByName(name)
                if (installed != null) {
                    manga.source = installed.id
                } else {
                    val candidate = resolver.resolve(
                        KotatsuManga(
                            title = manga.title,
                            url = manga.url,
                            source = name,
                        ),
                    )
                    if (candidate != null) {
                        manga.source = candidate.id
                    } else if (name.isNotBlank()) {
                        // Keep the name in the library instead of showing a bare number.
                        sourceManager.registerStubSourceName(manga.source, name)
                    } else {
                        // Source unknown and could not be resolved: keep the entry but
                        // record it so the user is told how many were skipped.
                        backup.unmatchedEntries += manga.title
                    }
                }
            }
        }

        // Resume from the last checkpoint after a process kill.
        val checkpoint = if (checkpointKey != null) RestoreCheckpoint.read(context) else null
        val startIndex = checkpoint?.takeIf { it.key == checkpointKey }?.index?.coerceIn(0, total) ?: 0
        restoreProgress = startIndex
        // Detect a repeated crash on the same in-flight title and skip it on the second try.
        val inflightIndex = RestoreInFlight.read(context)
        if (inflightIndex != null && inflightIndex == startIndex) {
            val counts = RestoreCrashCounts.read(context)
            val newCount = (counts[inflightIndex] ?: 0) + 1
            RestoreCrashCounts.write(context, inflightIndex, newCount)
            if (newCount >= 2) {
                skipTitles.add(inflightIndex)
                restoreProblems.add("Skipped title index $inflightIndex after repeated crash")
                RestoreTrace.log(context, "skipping title index $inflightIndex after $newCount crashes")
            }
        }
        RestoreInFlight.clear(context)
        if (startIndex > 0) {
            RestoreTrace.log(context, "resuming restore at $startIndex of $total")
            notifier.showRestoreProgress(
                context.getString(MR.strings.restore_resuming, startIndex, total),
                startIndex,
                restoreAmount,
            )
            lastProgressNotify = SystemClock.elapsedRealtime()
        }

        coroutineScope {
            // Restore categories
            if (backup.backupCategories.isNotEmpty()) {
                ensureActive()
                categoriesBackupRestorer.restoreCategories(backup.backupCategories) {
                    restoreProgress += 1
                    showRestoreProgress(restoreProgress, restoreAmount, context.getString(MR.strings.categories))
                }
            }

            ensureActive()
            preferenceBackupRestorer.restoreAppPreferences(backup.backupPreferences) {
                restoreProgress += 1
                showRestoreProgress(restoreProgress, restoreAmount, context.getString(MR.strings.app_settings))
            }
            ensureActive()
            preferenceBackupRestorer.restoreSourcePreferences(backup.backupSourcePreferences) {
                restoreProgress += 1
                showRestoreProgress(restoreProgress, restoreAmount, context.getString(MR.strings.source_settings))
            }

            // Restore individual manga
            backup.backupManga.forEachIndexed { index, manga ->
                if (index < startIndex) return@forEachIndexed
                if (skipTitles.contains(index)) {
                    RestoreTrace.log(context, "skipping title index $index (${manga.title})")
                    return@forEachIndexed
                }
                ensureActive()
                RestoreInFlight.write(context, index)
                RestoreTrace.log(context, "in flight: index $index, title url ${manga.url}")
                val titleStart = System.currentTimeMillis()
                mangaBackupRestorer.restoreManga(
                    manga,
                    backup.backupCategories,
                    onComplete = { manga ->
                        restoreProgress += 1
                        showRestoreProgress(restoreProgress, restoreAmount, manga.title)
                    },
                    onError = { manga, e ->
                        val sourceName = sourceMapping[manga.source] ?: manga.source.toString()
                        addError("${manga.title} [$sourceName]: ${e.message}")
                    },
                )
                RestoreInFlight.clear(context)
                val titleDuration = System.currentTimeMillis() - titleStart
                titleDurations.add(index to titleDuration)
                val done = index + 1
                if (checkpointKey != null && (done % CHECKPOINT_BATCH == 0 || done == total)) {
                    RestoreCheckpoint.write(context, checkpointKey, done)
                }
                if (done % TRACE_EVERY == 0 || done == total) {
                    RestoreTrace.log(context, "restored $done/$total (last title ${titleDuration}ms)")
                }
            }
        }
        // Log the slowest titles to help find restore stalls.
        titleDurations.sortedByDescending { it.second }.take(5).forEach { (idx, dur) ->
            RestoreTrace.log(context, "slow title index=$idx duration=${dur}ms")
        }
        restoreProblems.forEach { addError(it) }
        // TODO: optionally trigger online library + tracker update
    }

    private fun addError(message: String) {
        if (errors.size < MAX_ERRORS) {
            errors.add(Date() to message)
        }
    }

    /**
     * Called to update dialog in [BackupConst]
     *
     * Throttled to at most one update per 500 ms and per 1%.
     *
     * @param progress restore progress
     * @param amount total restoreAmount of manga
     * @param title title of restored manga
     */
    private fun showRestoreProgress(
        progress: Int,
        amount: Int,
        title: String,
    ) {
        val now = SystemClock.elapsedRealtime()
        val percent = if (amount > 0) (progress * 100) / amount else 0
        val due = progress <= 1 || progress >= amount ||
            now - lastProgressNotify >= PROGRESS_INTERVAL_MS ||
            percent >= lastProgressPercent + 1
        if (!due) return
        lastProgressNotify = now
        lastProgressPercent = percent
        notifier.showRestoreProgress(title, progress, amount)
    }

    internal fun writeErrorLog(): File {
        try {
            val file = context.createFileInCacheDir("mangetsu_restore.txt")
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
            file.bufferedWriter().use { out ->
                errors.forEach { (date, message) ->
                    out.write("[${sdf.format(date)}] $message\n")
                }
                val totals = KotatsuRestoreReport.totals()
                if (totals.isNotBlank() && totals != "resolved: ; pending: 0; failed: 0") {
                    out.write("\nRead progress: $totals\n")
                    KotatsuRestoreReport.allEntries().forEach { e ->
                        out.write("  manga=${e.mangaId} title=${e.title} status=${e.status} strategy=${e.strategy} approx=${e.approximate} backupId=${e.backupChapterId} liveIds=${e.liveChapterIds} reason=${e.reason}\n")
                    }
                }
            }
            return file
        } catch (e: Exception) {
            // Empty
        }
        return File("")
    }

    companion object {
        private const val CHECKPOINT_BATCH = 10
        private const val TRACE_EVERY = 50
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val MAX_ERRORS = 1000
    }
}
