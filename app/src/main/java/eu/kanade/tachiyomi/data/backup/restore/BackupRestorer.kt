package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuSourceResolver
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesBackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaBackupRestorer
import eu.kanade.tachiyomi.data.cover.CoverFinderJob
import eu.kanade.tachiyomi.data.library.LibraryCoverSyncJob
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceBackupRestorer
import eu.kanade.tachiyomi.util.BackupUtil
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

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    private val errors = mutableListOf<Pair<Date, String>>()

    suspend fun restore(uri: Uri) {
        val startTime = System.currentTimeMillis()
        restoreProgress = 0
        errors.clear()

        performRestore(uri)

        val endTime = System.currentTimeMillis()
        val time = endTime - startTime

        val logFile = writeErrorLog()

        val hasLog = errors.isNotEmpty() || eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.allEntries().isNotEmpty()
        notifier.showRestoreComplete(time, errors.size, logFile.parent, logFile.name, hasLog)
        // Rebuild library covers in the background after a restore.
        LibraryCoverSyncJob.start(context)
        // Restore fill: recover covers for blank titles. force => REPLACE policy, so a
        // queued/blocked job never swallows the restore fill.
        val onMobile = runCatching {
            uy.kohesive.injekt.Injekt.get<yokai.domain.base.BasePreferences>().downloadCoversOnMobileData().get()
        }.getOrDefault(false)
        val connected = runCatching { context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetworkInfo?.isConnected == true }.getOrDefault(false)
        val onWifi = runCatching { context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetworkInfo?.type == android.net.ConnectivityManager.TYPE_WIFI }.getOrDefault(false)
        if (!onMobile && !onWifi) {
            // Blocked by constraints: tell the user once; the job runs when Wi-Fi returns.
            runCatching {
                val nm = context.getSystemService(android.app.NotificationManager::class.java)
                val n = androidx.core.app.NotificationCompat.Builder(context, eu.kanade.tachiyomi.data.notification.Notifications.CHANNEL_LIBRARY_PROGRESS)
                    .setContentTitle("Covers")
                    .setContentText("Covers will finish when Wi-Fi is available")
                    .setSmallIcon(eu.kanade.tachiyomi.R.drawable.ic_mangetsu_notification)
                    .setAutoCancel(true)
                    .build()
                nm?.notify(9911, n)
            }
        }
        eu.kanade.tachiyomi.data.cover.CoverFinderJob.startAll(context, force = true)
        // Full scan of every restored title (chapters + covers), so nothing needs opening.
        eu.kanade.tachiyomi.data.library.LibraryHydrateJob.start(context)
        // Recompute the extension update badge from the actually installed extensions
        // so a stale count restored from a backup does not linger.
        runCatching { Injekt.get<ExtensionManager>().refreshInstalledExtensions() }
    }

    private suspend fun performRestore(uri: Uri) {
        val backup = BackupUtil.decodeBackup(context, uri)

        backup.unmatchedEntries.forEach { errors.add(Date() to "Not imported, no matching source: $it") }

        restoreAmount = backup.backupManga.size + 3 // +3 for categories, app prefs, source prefs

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
                    }
                }
            }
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
            backup.backupManga.forEach {
                ensureActive()
                mangaBackupRestorer.restoreManga(
                    it,
                    backup.backupCategories,
                    onComplete = { manga ->
                        restoreProgress += 1
                        showRestoreProgress(restoreProgress, restoreAmount, manga.title)
                    },
                    onError = { manga, e ->
                        val sourceName = sourceMapping[manga.source] ?: manga.source.toString()
                        errors.add(Date() to "${manga.title} [$sourceName]: ${e.message}")
                    },
                )
            }
        }
        // TODO: optionally trigger online library + tracker update
    }

    /**
     * Called to update dialog in [BackupConst]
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
                val totals = eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.totals()
                if (totals.isNotBlank() && totals != "resolved: ; pending: 0; failed: 0") {
                    out.write("\nRead progress: $totals\n")
                    eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.allEntries().forEach { e ->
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
}
