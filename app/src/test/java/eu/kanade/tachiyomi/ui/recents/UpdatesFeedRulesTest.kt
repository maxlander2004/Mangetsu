package eu.kanade.tachiyomi.ui.recents

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.ChapterHistory
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdatesFeedRulesTest {

    private fun chapter(
        id: Long?,
        name: String,
        number: Float,
        url: String = "https://site/manga/1/chapter-$number",
        scanlator: String? = null,
    ): Chapter = ChapterImpl().apply {
        this.id = id
        this.name = name
        this.url = url
        this.chapter_number = number
        this.scanlator = scanlator
    }

    @Test
    fun `same chapter id appears once`() {
        val rows = listOf(
            chapter(7, "Chapter 7", 7f),
            chapter(7, "Chapter 7", 7f),
        )
        assertEquals(1, UpdatesFeedRules.dedupeChaptersForManga(rows).size)
    }

    @Test
    fun `same chapter with a new url appears once`() {
        // A scanlator changed the URL, so the app stored two rows with different ids.
        val rows = listOf(
            chapter(1, "Chapter 7", 7f, "https://site/manga/1/chapter-7"),
            chapter(2, "Chapter 7", 7f, "https://site/manga/1/chapter-7-new"),
        )
        assertEquals(1, UpdatesFeedRules.dedupeChaptersForManga(rows).size)
    }

    @Test
    fun `different scanlators stay apart`() {
        val rows = listOf(
            chapter(1, "Chapter 7", 7f, scanlator = "A"),
            chapter(2, "Chapter 7", 7f, scanlator = "B"),
        )
        assertEquals(2, UpdatesFeedRules.dedupeChaptersForManga(rows).size)
    }

    @Test
    fun `main chapter is not added as an extra chapter`() {
        val main = chapter(1, "Chapter 7", 7f)
        val existing = listOf(ChapterHistory(chapter(2, "Chapter 6", 6f)))
        val incoming = listOf(
            ChapterHistory(main),
            ChapterHistory(chapter(2, "Chapter 6", 6f)),
            ChapterHistory(chapter(3, "Chapter 5", 5f)),
        )
        val added = UpdatesFeedRules.filterNewChapters(main, existing, incoming)
        assertEquals(listOf(3L), added.map { it.chapter.id })
    }

    @Test
    fun `empty or unknown chapters use the url as identity`() {
        val first = chapter(null, "", 0f, "https://site/a")
        val second = chapter(null, "", 0f, "https://site/b")
        assertEquals(2, UpdatesFeedRules.dedupeChaptersForManga(listOf(first, second)).size)
        assertTrue(
            UpdatesFeedRules.chapterKey(first)
                .startsWith("url:"),
        )
    }
}
