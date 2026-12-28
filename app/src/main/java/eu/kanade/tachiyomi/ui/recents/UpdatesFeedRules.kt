package eu.kanade.tachiyomi.ui.recents

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.ChapterHistory
import eu.kanade.tachiyomi.data.database.models.MangaChapter

/**
 * Pure rules for the Updates feed.
 *
 * A feed page can hold the same chapter more than once: a scanlator changes a chapter URL, an old
 * row stays in the database, or a new page repeats a row that is already on screen. These rules
 * keep one row per chapter, and never add a chapter that the card already shows.
 */
object UpdatesFeedRules {

    /** Identity of a chapter inside one manga. Scanlators stay apart on purpose. */
    fun chapterKey(chapter: Chapter): String {
        val name = chapter.name.trim().lowercase().replace(Regex("\\s+"), " ")
        val scanlator = chapter.scanlator.orEmpty().trim().lowercase()
        val number = chapter.chapter_number
        if (name.isBlank() && number == 0f) {
            return "url:${chapter.url.trim().lowercase()}"
        }
        return "n:$number|s:$scanlator|t:$name"
    }

    /** Keeps the first row for each chapter id and each chapter identity. */
    fun dedupeRows(rows: List<MangaChapter>): List<MangaChapter> {
        val seenIds = HashSet<Long>()
        val seenKeys = HashSet<String>()
        return rows.filter { row ->
            val chapter = row.chapter
            val id = chapter.id
            if (id != null && !seenIds.add(id)) return@filter false
            seenKeys.add("${row.manga.id}|${chapterKey(chapter)}")
        }
    }

    /** Keeps the first chapter for each id and each identity inside one manga. */
    fun dedupeChaptersForManga(chapters: List<Chapter>): List<Chapter> {
        val seenIds = HashSet<Long>()
        val seenKeys = HashSet<String>()
        return chapters.filter { chapter ->
            chapter.id?.let { id -> if (!seenIds.add(id)) return@filter false }
            seenKeys.add(chapterKey(chapter))
        }
    }

    /** Keeps the first item for each chapter id and each chapter identity. */
    fun dedupeChapters(chapters: List<ChapterHistory>): List<ChapterHistory> {
        val seenIds = HashSet<Long>()
        val seenKeys = HashSet<String>()
        return chapters.filter { item ->
            val id = item.chapter.id
            if (id != null && !seenIds.add(id)) return@filter false
            seenKeys.add(chapterKey(item.chapter))
        }
    }

    /**
     * Returns only the incoming chapters that the card does not show yet: not the main chapter and
     * not one of the expanded chapters, by id or by identity.
     */
    fun filterNewChapters(
        mainChapter: Chapter,
        existingExtras: List<ChapterHistory>,
        incoming: List<ChapterHistory>,
    ): List<ChapterHistory> {
        val knownIds = HashSet<Long>()
        mainChapter.id?.let { knownIds.add(it) }
        existingExtras.forEach { it.chapter.id?.let { id -> knownIds.add(id) } }
        val knownKeys = HashSet<String>()
        knownKeys.add(chapterKey(mainChapter))
        existingExtras.forEach { knownKeys.add(chapterKey(it.chapter)) }
        return dedupeChapters(incoming).filter { item ->
            val id = item.chapter.id
            (id == null || !knownIds.contains(id)) && !knownKeys.contains(chapterKey(item.chapter))
        }
    }
}
