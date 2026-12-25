package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import kotlinx.serialization.protobuf.ProtoBuf
import mihonbackup.Backup as MihonBackup
import mihonbackup.BackupManga as MihonBackupManga
import mihonbackup.BackupSource as MihonBackupSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackupRoundTripTest {

    @Test
    fun `a standard backup round trips in the same format`() {
        val chapter = eu.kanade.tachiyomi.data.backup.models.BackupChapter(
            url = "https://example.org/manga/1/chapter/1",
            name = "Chapter 1",
            read = true,
        )
        val manga = BackupManga(
            source = 42L,
            url = "https://example.org/manga/1",
            title = "Test Manga",
            chapters = listOf(chapter),
        )
        val backup = Backup(
            backupManga = listOf(manga),
            backupCategories = listOf(BackupCategory(name = "Default", order = 0)),
            backupSources = listOf(BackupSource(name = "Source", sourceId = 42L)),
        )

        val encoded = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), encoded)

        assertEquals(1, decoded.backupManga.size)
        assertEquals(42L, decoded.backupManga.single().source)
        assertEquals(1, decoded.backupSources.size)
        assertEquals(42L, decoded.backupSources.single().sourceId)
    }

    @Test
    fun `a foreign backup with an unknown source id is still read`() {
        val foreign = MihonBackup(
            backupManga = listOf(MihonBackupManga(source = 999L, url = "https://example.org/manga/2", title = "Foreign Manga")),
            backupSources = listOf(MihonBackupSource(name = "Unknown Source", sourceId = 999L)),
        )
        val encoded = ProtoBuf.encodeToByteArray(MihonBackup.serializer(), foreign)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), encoded)

        assertEquals(1, decoded.backupManga.size)
        assertEquals(999L, decoded.backupManga.single().source)
        assertEquals("Foreign Manga", decoded.backupManga.single().title)
    }

    @Test
    fun `unknown sources are counted`() {
        val sources = listOf(BackupSource(name = "Missing", sourceId = 5L))
        assertEquals(1, BackupSourceCompatibility.countUnknownSources(sources, emptySet(), emptySet()))
        assertEquals(0, BackupSourceCompatibility.countUnknownSources(sources, setOf(5L), emptySet()))
    }
}
