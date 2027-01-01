package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
import co.touchlab.kermit.Logger
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.kotatsu.KotatsuBackupCreator
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.domain.manga.models.Manga
import java.io.FileOutputStream
import java.time.Instant
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.sink
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.backup.BackupPreferences
import yokai.domain.manga.interactor.GetManga
import yokai.i18n.MR
import yokai.util.lang.getString

/** The files one backup run wrote, with the counts shown to the user. */
data class BackupResult(
    val files: List<Uri>,
    val mangaCount: Int,
    val categoryCount: Int,
    val readChapters: Int,
    val skippedSources: Set<String> = emptySet(),
)

class BackupCreator(
    val context: Context,
    private val categoriesBackupCreator: CategoriesBackupCreator = CategoriesBackupCreator(),
    private val mangaBackupCreator: MangaBackupCreator = MangaBackupCreator(),
    private val preferenceBackupCreator: PreferenceBackupCreator = PreferenceBackupCreator(),
    private val sourcesBackupCreator: SourcesBackupCreator = SourcesBackupCreator(),
    private val kotatsuBackupCreator: KotatsuBackupCreator = KotatsuBackupCreator(),
    private val getManga: GetManga = Injekt.get(),
) {

    val parser = ProtoBuf
    private val backupPreferences: BackupPreferences = Injekt.get()

    /**
     * Create a backup in the folder [uri] from database data.
     *
     * @param uri folder of the backup files
     * @param isAutoBackup backup called from scheduled backup job
     * @param format which files to write, one or both
     */
    suspend fun createBackup(
        uri: Uri,
        options: BackupOptions,
        isAutoBackup: Boolean,
        format: BackupFormat = BackupFormat.BOTH,
    ): BackupResult {
        val createdFiles = mutableListOf<UniFile>()
        try {
            val dir = UniFile.fromUri(context, uri)
                ?: throw IllegalStateException("Unable to retrieve backup destination")
            if (!dir.isDirectory) {
                throw IllegalStateException("Backup destination is not a folder")
            }

            // Delete older backups of each format that this run writes.
            if (isAutoBackup) deleteOldBackups(dir, format)

            val readNotFavorites = if (options.readManga) getManga.awaitReadNotFavorites() else emptyList()
            val backupManga = backupMangas(getManga.awaitFavorites() + readNotFavorites, options)
            val backup = Backup(
                backupManga = backupManga,
                backupCategories = backupCategories(options),
                backupSources = backupSources(backupManga),
                backupPreferences = backupAppPreferences(options),
                backupSourcePreferences = backupSourcePreferences(options),
            )

            // Both files of a run share one timestamp, so they are easy to pair.
            val timestamp = Backup.currentTimestamp()
            var kotatsuStats: KotatsuBackupCreator.Stats? = null

            if (format.includesTachiyomi) {
                val file = dir.createFile(Backup.getBackupFilename(timestamp))
                    ?: throw IllegalStateException("Unable to create backup file")
                createdFiles += file

                file.openOutputStream().also {
                    // Force overwrite old file
                    (it as? FileOutputStream)?.channel?.truncate(0)
                }.sink().gzip().buffer().use { sink ->
                    val writer = BackupWriter(sink, parser)
                    backup.backupManga.forEach(writer::writeEntry)
                    writer.writeMetadata(backup.copy(backupManga = emptyList()))
                    if (writer.isEmpty) {
                        throw IllegalStateException(context.getString(MR.strings.empty_backup_error))
                    }
                }

                // Make sure it's a valid backup file
                BackupFileValidator().validate(context, file.uri)
            }

            if (format.includesKotatsu) {
                val file = dir.createFile(Backup.getKotatsuBackupFilename(timestamp))
                    ?: throw IllegalStateException("Unable to create backup file")
                createdFiles += file

                file.openOutputStream().also {
                    (it as? FileOutputStream)?.channel?.truncate(0)
                }.use { out ->
                    kotatsuStats = kotatsuBackupCreator.create(backup, out)
                }
            }

            if (isAutoBackup) {
                backupPreferences.lastAutoBackupTimestamp().set(Instant.now().toEpochMilli())
            }

            return BackupResult(
                files = createdFiles.map(UniFile::getUri),
                mangaCount = kotatsuStats?.mangas ?: backup.backupManga.size,
                categoryCount = backup.backupCategories.size,
                readChapters = kotatsuStats?.readChapters
                    ?: backup.backupManga.sumOf { manga -> manga.chapters.count { it.read } },
                skippedSources = kotatsuStats?.skippedSources.orEmpty(),
            )
        } catch (e: Exception) {
            Logger.e(e) { "Backup failed: ${e.message}" }
            createdFiles.forEach { runCatching { it.delete() } }
            throw e
        }
    }

    /** Keeps [numberOfBackups] files of each format this run writes. */
    private fun deleteOldBackups(dir: UniFile, format: BackupFormat) {
        val numberOfBackups = backupPreferences.numberOfBackups().get()
        val regexes = buildList {
            if (format.includesTachiyomi) add(Backup.filenameRegex)
            if (format.includesKotatsu) add(Backup.kotatsuFilenameRegex)
        }
        regexes.forEach { regex ->
            dir.listFiles { _, filename -> regex.matches(filename) }
                .orEmpty()
                .sortedByDescending { it.name }
                .drop(numberOfBackups - 1)
                .forEach { it.delete() }
        }
    }

    private suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    private suspend fun backupMangas(mangas: List<Manga>, options: BackupOptions): List<BackupManga> {
        if (!options.libraryEntries) return emptyList()

        return mangaBackupCreator(mangas, options)
    }

    private fun backupSources(mangas: List<BackupManga>): List<BackupSource> {
        return sourcesBackupCreator(mangas)
    }

    private fun backupAppPreferences(options: BackupOptions): List<BackupPreference> {
        if (!options.appPrefs) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.includePrivate)
    }

    private fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> {
        if (!options.sourcePrefs) return emptyList()

        return preferenceBackupCreator.createSource(includePrivatePreferences = options.includePrivate)
    }
}
