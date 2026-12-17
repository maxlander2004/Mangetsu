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
import eu.kanade.tachiyomi.data.library.LibraryCoverSyncJob
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceBackupRestorer
import eu.kanade.tachiyomi.util.system.rethrowIfCancellation
import kotlinx.coroutines.CancellationException
import yokai.data.DatabaseHandler
import eu.kanade.tachiyomi.util.BackupUtil
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import yokai.i18n.MR
import yokai.util.lang.getString
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

private class RestoreItemFailed(message: String) : Exception(message)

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

        BackupRestoreReport.clear()
        performRestore(uri)
        BackupRestoreReport.save(context)

        val endTime = System.currentTimeMillis()
        val time = endTime - startTime

        val logFile = writeErrorLog()

        val hasLog = errors.isNotEmpty() || eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.allEntries().isNotEmpty()
        notifier.showRestoreComplete(time, errors.size, logFile.parent, logFile.name, hasLog)
        // Rebuild library covers in the background after a restore.
        LibraryCoverSyncJob.start(context)
        // Recompute the extension update badge from the actually installed extensions
        // so a stale count restored from a backup does not linger.
        runCatching { Injekt.get<ExtensionManager>().refreshInstalledExtensions() }
    }

    private suspend fun performRestore(uri: Uri) {
        val backup = BackupUtil.decodeBackup(context, uri)

        backup.unmatchedEntries.forEach {
            errors.add(Date() to "Not imported, no matching source: $it")
            BackupRestoreReport.skipped(it, "No matching source")
        }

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

            // Restore individual manga. Each title gets its own transaction so one bad entry
            // does not leave half a library behind and the restore keeps going.
            val handler = Injekt.get<DatabaseHandler>()
            backup.backupManga.forEach { backupManga ->
                ensureActive()
                var failure: String? = null
                try {
                    handler.await(inTransaction = true) {
                        mangaBackupRestorer.restoreManga(
                            backupManga,
                            backup.backupCategories,
                            onComplete = { manga ->
                                showRestoreProgress(restoreProgress + 1, restoreAmount, manga.title)
                            },
                            onError = { manga, e ->
                                val sourceName = sourceMapping[manga.source] ?: manga.source.toString()
                                failure = "${manga.title} [$sourceName]: ${e.message}"
                                throw RestoreItemFailed(failure ?: "Restore failed")
                            },
                        )
                    }
                    if (failure == null) {
                        BackupRestoreReport.restored(backupManga.title)
                    }
                } catch (e: RestoreItemFailed) {
                    val reason = failure ?: e.message ?: "Restore failed"
                    errors.add(Date() to reason)
                    BackupRestoreReport.failed(backupManga.title, reason)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = "${backupManga.title}: ${e.message ?: e::class.simpleName}"
                    errors.add(Date() to reason)
                    BackupRestoreReport.failed(backupManga.title, reason)
                }
                restoreProgress += 1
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
            val file = context.createFileInCacheDir("yokai_restore.txt")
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
