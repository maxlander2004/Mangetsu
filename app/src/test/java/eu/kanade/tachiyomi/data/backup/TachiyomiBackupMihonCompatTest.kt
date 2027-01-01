package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.data.backup.BackupWriter
import kotlinx.serialization.protobuf.ProtoBuf
import mihonbackup.Backup as MihonBackup
import mihonbackup.BackupManga as MihonBackupManga
import mihonbackup.BackupReader as MihonBackupReader
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TachiyomiBackupMihonCompatTest {

    @Test
    fun `a Mangetsu Tachiyomi backup decodes with Mihon's real model`() {
        val chapter = BackupChapter(
            url = "https://example.org/manga/1/chapter/1",
            name = "Chapter 1",
            read = true,
            lastPageRead = 5,
            chapterNumber = 1f,
        )
        val manga = BackupManga(
            source = 42L,
            url = "https://example.org/manga/1",
            title = "Test Manga",
            artist = "Artist",
            author = "Author",
            description = "Description",
            genre = listOf("Action"),
            status = 1,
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
            history = listOf(BackupHistory("https://example.org/manga/1/chapter/1", 1_700_000_100_000, 10)),
            altTitle = "Alternate",
        )
        val backup = Backup(
            backupManga = listOf(manga),
            backupCategories = listOf(BackupCategory(name = "Default", order = 0)),
            backupSources = listOf(BackupSource(name = "Source", sourceId = 42L)),
        )

        val buffer = Buffer()
        val writer = BackupWriter(buffer, ProtoBuf)
        backup.backupManga.forEach(writer::writeEntry)
        writer.writeMetadata(backup.copy(backupManga = emptyList()))
        val encoded = buffer.readByteArray()

        val reader = MihonBackupReader(Buffer().write(encoded), ProtoBuf)
        val entries = mutableListOf<MihonBackupManga>()
        while (reader.nextEntry()) entries += reader.readEntry()
        val metadata = reader.readMetadata()
        val decoded = MihonBackup(
            backupManga = entries,
            backupCategories = metadata.backupCategories,
            backupSources = metadata.backupSources,
        )

        assertEquals(1, decoded.backupManga.size)
        val m = decoded.backupManga.single()
        assertEquals(42L, m.source)
        assertEquals("https://example.org/manga/1", m.url)
        assertEquals("Test Manga", m.title)
        assertEquals("Artist", m.artist)
        assertEquals("Author", m.author)
        assertEquals("Description", m.description)
        assertEquals(listOf("Action"), m.genre)
        assertEquals(1, m.status)
        assertEquals("https://example.org/cover.jpg", m.thumbnailUrl)
        assertEquals(1_700_000_000_000, m.dateAdded)
        assertEquals(true, m.favorite)
        assertEquals(1, m.chapters.size)
        assertEquals("https://example.org/manga/1/chapter/1", m.chapters.single().url)
        assertEquals(1, m.history.size)
        assertEquals("https://example.org/manga/1/chapter/1", m.history.single().url)
        assertEquals(1, m.tracking.size)
        assertEquals(99L, m.tracking.single().mediaId)
        assertEquals(1, decoded.backupCategories.size)
        assertEquals("Default", decoded.backupCategories.single().name)
        assertEquals(1, decoded.backupSources.size)
        assertEquals(42L, decoded.backupSources.single().sourceId)
    }
}
