package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okio.buffer
import okio.gzip
import okio.sink
import java.io.ByteArrayOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Mihon-compatible models, copied in shape from Mihon v0.18 so the test can prove that a backup
 * written by Mangetsu decodes with Mihon's own protobuf schema.
 */
@Serializable
data class MihonBackup(
    @ProtoNumber(1) val backupManga: List<MihonBackupManga> = emptyList(),
    @ProtoNumber(2) val backupCategories: List<MihonBackupCategory> = emptyList(),
    @ProtoNumber(101) val backupSources: List<MihonBackupSource> = emptyList(),
)

@Serializable
data class MihonBackupManga(
    @ProtoNumber(1) var source: Long,
    @ProtoNumber(2) var url: String,
    @ProtoNumber(3) var title: String = "",
    @ProtoNumber(4) var artist: String? = null,
    @ProtoNumber(5) var author: String? = null,
    @ProtoNumber(6) var description: String? = null,
    @ProtoNumber(7) var genre: List<String> = emptyList(),
    @ProtoNumber(8) var status: Int = 0,
    @ProtoNumber(9) var thumbnailUrl: String? = null,
    @ProtoNumber(13) var dateAdded: Long = 0,
    @ProtoNumber(14) var viewer: Int = 0,
    @ProtoNumber(16) var chapters: List<MihonBackupChapter> = emptyList(),
    @ProtoNumber(17) var categories: List<Long> = emptyList(),
    @ProtoNumber(18) var tracking: List<MihonBackupTracking> = emptyList(),
    @ProtoNumber(100) var favorite: Boolean = true,
    @ProtoNumber(101) var chapterFlags: Int = 0,
    @ProtoNumber(103) var viewer_flags: Int? = null,
    @ProtoNumber(104) var history: List<MihonBackupHistory> = emptyList(),
    @ProtoNumber(105) var updateStrategy: UpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
    @ProtoNumber(108) var excludedScanlators: List<String> = emptyList(),
    @ProtoNumber(109) var version: Long = 0,
)

@Serializable
data class MihonBackupChapter(
    @ProtoNumber(1) var url: String,
    @ProtoNumber(2) var name: String,
    @ProtoNumber(3) var scanlator: String? = null,
    @ProtoNumber(4) var read: Boolean = false,
    @ProtoNumber(5) var bookmark: Boolean = false,
    @ProtoNumber(6) var lastPageRead: Int = 0,
    @ProtoNumber(7) var dateFetch: Long = 0,
    @ProtoNumber(8) var dateUpload: Long = 0,
    @ProtoNumber(9) var chapterNumber: Float = 0f,
    @ProtoNumber(10) var sourceOrder: Int = 0,
    @ProtoNumber(13) var memo: ByteArray = ByteArray(0),
)

@Serializable
data class MihonBackupHistory(
    @ProtoNumber(1) var url: String,
    @ProtoNumber(2) var lastRead: Long,
    @ProtoNumber(3) var readDuration: Long = 0,
)

@Serializable
data class MihonBackupTracking(
    @ProtoNumber(1) var syncId: Int,
    @ProtoNumber(2) var libraryId: Long,
    @ProtoNumber(3) var mediaIdInt: Int = 0,
    @ProtoNumber(4) var trackingUrl: String = "",
    @ProtoNumber(5) var title: String = "",
    @ProtoNumber(6) var lastChapterRead: Float = 0f,
    @ProtoNumber(7) var totalChapters: Int = 0,
    @ProtoNumber(8) var score: Float = 0f,
    @ProtoNumber(9) var status: Int = 0,
    @ProtoNumber(10) var startedReadingDate: Long = 0,
    @ProtoNumber(11) var finishedReadingDate: Long = 0,
    @ProtoNumber(100) var mediaId: Long = 0,
)

@Serializable
data class MihonBackupCategory(
    @ProtoNumber(1) var name: String,
    @ProtoNumber(2) var order: Int = 0,
    @ProtoNumber(100) var flags: Int = 0,
)

@Serializable
data class MihonBackupSource(
    @ProtoNumber(1) var name: String = "",
    @ProtoNumber(2) var sourceId: Long,
)

class TachiyomiBackupMihonCompatTest {

    @Test
    fun `a Mangetsu Tachiyomi backup decodes with Mihon's model`() {
        val chapter = BackupChapter(
            url = "/chapter/1",
            name = "Chapter 1",
            read = true,
            lastPageRead = 5,
            chapterNumber = 1f,
        )
        val manga = BackupManga(
            source = 42L,
            url = "/manga/1",
            title = "Test Manga",
            author = "Author",
            genre = listOf("Action"),
            thumbnailUrl = "https://example.org/cover.jpg",
            favorite = true,
            dateAdded = 1_700_000_000_000,
            chapters = listOf(chapter),
            categories = listOf(0),
            tracking = listOf(
                BackupTracking(
                    syncId = 1,
                    libraryId = 7L,
                    title = "Test Manga",
                    mediaId = 99L,
                ),
            ),
            history = listOf(BackupHistory("/chapter/1", 1_700_000_100_000, 10)),
            altTitle = "Alternate",
        )
        val backup = Backup(
            backupManga = listOf(manga),
            backupCategories = listOf(BackupCategory(name = "Default", order = 0)),
            backupSources = listOf(BackupSource(name = "Source", sourceId = 42L)),
        )

        val encoded = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(MihonBackup.serializer(), encoded)

        assertEquals(1, decoded.backupManga.size)
        val m = decoded.backupManga.single()
        assertEquals(42L, m.source)
        assertEquals("/manga/1", m.url)
        assertEquals("Test Manga", m.title)
        assertEquals(true, m.favorite)
        assertEquals(1, m.chapters.size)
        assertEquals("/chapter/1", m.chapters.single().url)
        assertEquals(1, m.history.size)
        assertEquals("/chapter/1", m.history.single().url)
        assertEquals(1, m.tracking.size)
        assertEquals(99L, m.tracking.single().mediaId)
        assertEquals(1, decoded.backupCategories.size)
        assertEquals("Default", decoded.backupCategories.single().name)
        assertEquals(1, decoded.backupSources.size)
        assertEquals(42L, decoded.backupSources.single().sourceId)
    }
}
