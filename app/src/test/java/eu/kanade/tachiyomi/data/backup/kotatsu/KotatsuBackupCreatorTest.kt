package eu.kanade.tachiyomi.data.backup.kotatsu

import eu.kanade.tachiyomi.data.backup.create.kotatsu.KotatsuBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuBackupIndex
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuCategory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuFavourite
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuHistory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuIndexEntry
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuSourceBackup
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.kotatsuJson
import eu.kanade.tachiyomi.source.kotatsu.KotatsuUid
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.serialization.decodeFromString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotatsuBackupCreatorTest {

    private val parser = "AQUAMANGA"
    private val baseUrl = "https://aquareader.org"

    private class FakeSources(
        private val parsers: Map<Long, String> = mapOf(1L to "AQUAMANGA"),
        private val bases: Map<Long, String> = mapOf(1L to "https://aquareader.org"),
    ) : KotatsuBackupCreator.SourceInfo {
        override fun parserName(sourceId: Long): String? = parsers[sourceId]
        override fun publicUrl(sourceId: Long, url: String): String? = null
        override fun baseUrl(sourceId: Long): String? = bases[sourceId]
        override fun label(sourceId: Long): String = "source-$sourceId"
    }

    private fun chapter(
        url: String,
        sourceOrder: Int,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Int = 0,
    ) = BackupChapter(
        url = url,
        name = url,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        sourceOrder = sourceOrder,
    )

    private fun manga(
        url: String = "/manga/one/",
        source: Long = 1L,
        chapters: List<BackupChapter> = listOf(
            chapter("/manga/one/2", 0),
            chapter("/manga/one/1", 1, read = true),
        ),
        history: List<BackupHistory> = emptyList(),
        categories: List<Int> = emptyList(),
    ) = BackupManga(
        source = source,
        url = url,
        title = "One",
        genre = listOf("Action", "Fantasy"),
        thumbnailUrl = "https://example.org/cover.webp",
        dateAdded = 1_700_000_000_000,
        chapters = chapters,
        categories = categories,
        history = history,
    )

    private fun backup(
        mangas: List<BackupManga>,
        categories: List<BackupCategory> = emptyList(),
    ) = Backup(backupManga = mangas, backupCategories = categories)

    private fun create(
        backup: Backup,
        sources: KotatsuBackupCreator.SourceInfo = FakeSources(),
    ): Pair<Map<String, String>, KotatsuBackupCreator.Stats> {
        val out = ByteArrayOutputStream()
        val stats = KotatsuBackupCreator(sources).create(backup, out)
        val sections = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                sections[entry.name] = zip.readBytes().decodeToString()
            }
        }
        return sections to stats
    }

    @Test
    fun `writes the sections of a Kotatsu backup`() {
        val (sections, stats) = create(backup(listOf(manga())))

        assertEquals(
            listOf("index", "history", "categories", "favourites", "bookmarks", "sources"),
            sections.keys.toList(),
        )
        assertEquals(1, stats.mangas)

        val index = kotatsuJson.decodeFromString<List<KotatsuBackupIndex>>(sections.getValue("index"))
        assertEquals(1, index.size)
        assertTrue(index.single().appId.isNotBlank())
        assertTrue(index.single().createdAt > 0L)

        // The chapter index is not part of a Kotatsu backup.
        val chapterIndex = kotatsuJson.decodeFromString<List<KotatsuIndexEntry>>(sections.getValue("index"))
        assertTrue(chapterIndex.all { it.chapters.isEmpty() })
    }

    @Test
    fun `sources lists the parsers of the exported manga only`() {
        val (sections, _) = create(backup(listOf(manga(source = 1L), manga(url = "/manga/two/", source = 99L))))

        val sources = kotatsuJson.decodeFromString<List<KotatsuSourceBackup>>(sections.getValue("sources"))
        assertEquals(listOf("AQUAMANGA"), sources.map { it.source })
        assertTrue(sources.single().enabled)
    }

    @Test
    fun `manga and chapter ids are the Kotatsu hash`() {
        val url = "/manga/one/"
        val (sections, _) = create(backup(listOf(manga(url = url))))

        val favourites = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites"))
        val expectedMangaId = KotatsuUid.generate(parser, url)
        assertEquals(expectedMangaId, favourites.single().mangaId)
        assertEquals(expectedMangaId, favourites.single().manga?.id)

        val history = kotatsuJson.decodeFromString<List<KotatsuHistory>>(sections.getValue("history"))
        assertEquals(
            KotatsuUid.generate(parser, "/manga/one/1"),
            history.single().chapterId,
        )
    }

    @Test
    fun `favourite holds the real parser name and a public url`() {
        val (sections, _) = create(backup(listOf(manga())))

        val entry = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites")).single()
        val manga = entry.manga!!
        assertEquals(parser, manga.source)
        assertEquals("$baseUrl/manga/one/", manga.publicUrl)
        assertEquals(listOf("Action", "Fantasy"), manga.tagTitles)
        assertNull(manga.state)
    }

    @Test
    fun `categories keep a one based id and map from the library order`() {
        val categories = listOf(
            BackupCategory(name = "Read later", order = 0),
            BackupCategory(name = "Favourites", order = 1),
        )
        val (sections, stats) = create(backup(listOf(manga(categories = listOf(1))), categories))

        assertEquals(2, stats.categories)
        val written = kotatsuJson.decodeFromString<List<KotatsuCategory>>(sections.getValue("categories"))
        assertEquals(listOf(1L, 2L), written.map { it.categoryId })
        assertEquals(listOf("Read later", "Favourites"), written.map { it.title })

        val favourite = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites")).single()
        assertEquals(2L, favourite.categoryId)
    }

    @Test
    fun `manga with no category goes in the default category`() {
        val (sections, _) = create(backup(listOf(manga())))

        val favourite = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites")).single()
        assertEquals(0L, favourite.categoryId)
    }

    @Test
    fun `history is a position in the chapter list from the oldest`() {
        // Yokai order: 0 is the newest chapter.
        val chapters = listOf(
            chapter("/c4", 0),
            chapter("/c3", 1),
            chapter("/c2", 2, read = true),
            chapter("/c1", 3, read = true),
        )
        val (sections, _) = create(
            backup(listOf(manga(chapters = chapters, history = listOf(BackupHistory("/c2", 1_700_000_500_000))))),
        )

        val history = kotatsuJson.decodeFromString<List<KotatsuHistory>>(sections.getValue("history")).single()
        assertEquals(4, history.chapters)
        assertEquals(KotatsuUid.generate(parser, "/c2"), history.chapterId)
        // /c2 is the second chapter counted from the oldest of four, so two of four are read.
        assertEquals(0.5f, history.percent, 0.0001f)
        assertEquals(1_700_000_500_000, history.updatedAt)
    }

    @Test
    fun `history-only manga keeps its row and library entry`() {
        val histories = listOf(
            BackupHistory("/manga/one/1", 1_700_000_900_000),
            BackupHistory("/manga/one/2", 1_700_000_100_000),
        )
        val (sections, stats) = create(backup(listOf(manga(history = histories))))

        val history = kotatsuJson.decodeFromString<List<KotatsuHistory>>(sections.getValue("history")).single()
        assertEquals(KotatsuUid.generate(parser, "/manga/one/1"), history.chapterId)
        // The first row of a list is not the newest: the newest read time is kept.
        assertEquals(1_700_000_900_000, history.updatedAt)
        assertEquals(1_700_000_100_000, history.createdAt)
        assertEquals(1, stats.mangas)
    }

    @Test
    fun `manga with no read data has no history row`() {
        val chapters = listOf(chapter("/c2", 0), chapter("/c1", 1))
        val (sections, stats) = create(backup(listOf(manga(chapters = chapters))))

        assertTrue(kotatsuJson.decodeFromString<List<KotatsuHistory>>(sections.getValue("history")).isEmpty())
        assertFalse(kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites")).isEmpty())
        assertEquals(0, stats.readChapters)
    }

    @Test
    fun `no chapters means no history row`() {
        val (sections, _) = create(backup(listOf(manga(chapters = emptyList()))))

        assertTrue(kotatsuJson.decodeFromString<List<KotatsuHistory>>(sections.getValue("history")).isEmpty())
    }

    @Test
    fun `source without a Kotatsu parser is skipped and reported`() {
        val (sections, stats) = create(
            backup(listOf(manga(source = 1L), manga(url = "/manga/two/", source = 99L))),
        )

        val favourites = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites"))
        assertEquals(1, favourites.size)
        assertEquals(1, stats.mangas)
        assertEquals(1, stats.skippedMangas)
        assertEquals(setOf("source-99"), stats.skippedSources)
    }

    @Test
    fun `bookmarks are not invented`() {
        val chapters = listOf(chapter("/c2", 0, bookmark = true), chapter("/c1", 1, bookmark = true))
        val (sections, _) = create(backup(listOf(manga(chapters = chapters))))

        assertEquals("[]", sections.getValue("bookmarks"))
    }

    @Test
    fun `tag ids are stable for the same title`() {
        val (first, _) = create(backup(listOf(manga())))
        val (second, _) = create(backup(listOf(manga())))

        val tags = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(first.getValue("favourites"))
            .single().manga!!.tags
        val other = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(second.getValue("favourites"))
            .single().manga!!.tags

        assertEquals(tags.map { it.id }, other.map { it.id })
        assertTrue(tags.all { it.source == parser })
    }

    @Test
    fun `manga without a status has no state`() {
        val (sections, _) = create(backup(listOf(manga())))

        val favourite = kotatsuJson.decodeFromString<List<KotatsuFavourite>>(sections.getValue("favourites")).single()
        assertNull(favourite.manga?.state)
    }
}
