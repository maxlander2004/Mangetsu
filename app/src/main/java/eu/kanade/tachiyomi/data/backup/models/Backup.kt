package eu.kanade.tachiyomi.data.backup.models

import eu.kanade.tachiyomi.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class Backup(
    @ProtoNumber(1) val backupManga: List<BackupManga>,
    @ProtoNumber(2) var backupCategories: List<BackupCategory> = emptyList(),
    //@ProtoNumber(100) var backupBrokenSources: List<BrokenBackupSource> = emptyList(),
    @ProtoNumber(101) var backupSources: List<BackupSource> = emptyList(),
    @ProtoNumber(104) var backupPreferences: List<BackupPreference> = emptyList(),
    @ProtoNumber(105) var backupSourcePreferences: List<BackupSourcePreferences> = emptyList(),
) {

    /**
     * Library entries of a converted backup that could not be matched to a source here.
     */
    @Transient
    var unmatchedEntries: List<String> = emptyList()

    companion object {
        val filenameRegex = """(${BuildConfig.APPLICATION_ID}|tachiyomi)?_\d+-\d+-\d+_\d+-\d+\.(tachibk|proto\.gz)""".toRegex()
        val kotatsuFilenameRegex =
            """(${BuildConfig.APPLICATION_ID}|tachiyomi)?_\d+-\d+-\d+_\d+-\d+\.bk\.zip""".toRegex()

        fun getBackupFilename(): String = getBackupFilename(currentTimestamp())

        fun getBackupFilename(timestamp: String): String =
            "${BuildConfig.APPLICATION_ID}_$timestamp.tachibk"

        fun getKotatsuBackupFilename(timestamp: String): String =
            "${BuildConfig.APPLICATION_ID}_$timestamp.bk.zip"

        /** The date part of a backup file name, the same for every file of one run. */
        fun currentTimestamp(): String =
            SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.getDefault()).format(Date())
    }
}
