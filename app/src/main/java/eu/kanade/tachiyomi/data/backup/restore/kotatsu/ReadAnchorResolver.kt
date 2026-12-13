package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import kotlin.math.ceil

/**
 * Pure, testable resolver that turns a Kotatsu read anchor into a concrete live
 * chapter and the set of chapters that should be marked as read.
 *
 * No Android or database dependencies.
 */
data class ReadAnchorInput(
    val chapterId: Long? = null,
    val page: Int = 0,
    val percent: Float = 0f,
    val chaptersCount: Int? = null,
    val indexPosition: Int? = null, // position from oldest in the index list
    val name: String? = null,
    val number: Float? = null,
    val url: String? = null,
)

data class LiveChapter(
    val url: String,
    val name: String? = null,
    val number: Float? = null,
    val uploadDate: Long? = null,
    val sourceOrder: Int? = null,
    val kotatsuId: Long? = null,
)

data class ReadAnchorResolution(
    val anchorChapter: LiveChapter,
    val strategy: String,
    val idsToMarkRead: List<String>,
    val anchorIsFinished: Boolean,
    val approximate: Boolean = false,
    val reason: String? = null,
)

/**
 * Single named rule for the last-read chapter. When true, the last-read chapter is
 * treated as fully read ("read"); when false (default) it stays in progress
 * ("in progress") and its page is saved for resuming.
 */
const val TREAT_LAST_READ_CHAPTER_AS_READ: Boolean = false

sealed class ReadAnchorResult {
    data class Resolved(val resolution: ReadAnchorResolution) : ReadAnchorResult()
    data class Failed(val reason: String) : ReadAnchorResult()
}

object ReadAnchorResolver {

    private const val EPSILON = 1e-6f

    fun resolve(anchor: ReadAnchorInput, chapters: List<LiveChapter>): ReadAnchorResult {
        if (chapters.isEmpty()) return ReadAnchorResult.Failed("no live chapters")

        // Determine chronological order (oldest -> newest). The input list is
        // normally newest-first (Yokai convention); dates and numbers are only
        // used to detect when it is already oldest-first.
        val oldestFirst = chronologicalOrder(chapters)

        // Strategy 1: exact Kotatsu chapter id.
        anchor.chapterId?.let { id ->
            val candidates = chapters.filter { it.kotatsuId != null && it.kotatsuId == id }
            if (candidates.size == 1) {
                return buildResolution(anchor, candidates.first(), "kotatsu-id", oldestFirst, chapters)
            }
        }

        // Strategy 2: exact URL.
        anchor.url?.takeIf { it.isNotBlank() }?.let { u ->
            val candidates = chapters.filter { it.url == u }
            if (candidates.size == 1) {
                return buildResolution(anchor, candidates.first(), "url", oldestFirst, chapters)
            }
        }

        // Strategy 3: normalised name (exact, no contains).
        anchor.name?.takeIf { it.isNotBlank() }?.let { n ->
            val norm = normalize(n)
            val candidates = chapters.filter { it.name != null && normalize(it.name!!) == norm }
            if (candidates.size == 1) {
                return buildResolution(anchor, candidates.first(), "name", oldestFirst, chapters)
            }
        }

        // Strategy 4: chapter number, only if unique.
        anchor.number?.takeIf { it > 0f }?.let { num ->
            val candidates = chapters.filter { it.number != null && it.number!! > 0f && kotlin.math.abs(it.number!! - num) < 0.001f }
            if (candidates.size == 1) {
                return buildResolution(anchor, candidates.first(), "number", oldestFirst, chapters)
            }
        }

        // Strategy 5: position from oldest.
        val knownCount = anchor.chaptersCount?.takeIf { it > 0 }
        val approximate = knownCount == null
        // When the backup count is unknown we fall back to the live chapter count,
        // which may have grown since the backup. Treat that result as approximate.
        val count = (knownCount ?: chapters.size).coerceAtLeast(1)
        val position = if (anchor.indexPosition != null && anchor.indexPosition >= 0) {
            anchor.indexPosition
        } else if (anchor.percent > 0f) {
            // Kotatsu reader: read chapters = ceil(percent * chapterCount).
            // Anchor index is that count minus one (0-based from oldest).
            // Formula observed in Kotatsu reader (version unknown) - verify against
            // the installed reader before relying on edge cases.
            val rawIdx = ceil(anchor.percent * count - EPSILON).toInt() - 1
            if (knownCount == null) {
                // Safety margin of 1 chapter when the count is unknown, so a grown
                // series does not over-mark chapters that were never read.
                rawIdx - 1
            } else {
                rawIdx
            }
        } else {
            null
        }
        if (position != null) {
            val maxIndex = if (knownCount != null) {
                minOf(oldestFirst.size - 1, knownCount - 1)
            } else {
                oldestFirst.size - 1
            }
            val clamped = position.coerceIn(0, maxIndex.coerceAtLeast(0))
            val ch = oldestFirst.getOrElse(clamped) { null }
            if (ch != null) {
                return buildResolution(anchor, ch, "position", oldestFirst, chapters, approximate)
            }
        }

        return ReadAnchorResult.Failed("no unique match")
    }

    private fun buildResolution(
        anchor: ReadAnchorInput,
        anchorChapter: LiveChapter,
        strategy: String,
        oldestFirst: List<LiveChapter>,
        chapters: List<LiveChapter>,
        approximate: Boolean = false,
    ): ReadAnchorResult {
        val anchorIndex = oldestFirst.indexOf(anchorChapter)
        val older = if (anchorIndex >= 0) oldestFirst.take(anchorIndex) else emptyList()
        val nothingRead = anchor.percent <= 0f && anchor.page <= 0 &&
            (anchor.chapterId == null) &&
            (anchor.number == null || anchor.number!! <= 0f) &&
            (anchor.url.isNullOrBlank()) &&
            (anchor.name.isNullOrBlank())
        val finishedByPercent = !nothingRead && anchor.percent >= 0.99f
        val finished = if (TREAT_LAST_READ_CHAPTER_AS_READ) {
            !nothingRead
        } else {
            finishedByPercent
        }
        val idsToMark = if (nothingRead) {
            emptyList()
        } else {
            (older.map { it.url } + if (finished) listOf(anchorChapter.url) else emptyList()).distinct()
        }
        val isFinished = if (nothingRead) false else finished
        // Never mark more chapters than the computed position allows.
        val cappedIds = idsToMark.take(older.size + if (finished) 1 else 0)
        return ReadAnchorResult.Resolved(
            ReadAnchorResolution(
                anchorChapter = anchorChapter,
                strategy = strategy,
                idsToMarkRead = cappedIds,
                anchorIsFinished = isFinished,
                approximate = approximate,
                reason = if (approximate) "approximate" else null,
            ),
        )
    }

    private fun chronologicalOrder(chapters: List<LiveChapter>): List<LiveChapter> {
        // Detect orientation using the first and last dated chapters. When the first
        // dated chapter has a larger date than the last, the list is newest-first
        // and must be reversed. Chapters with date 0 are ignored for detection.
        val dated = chapters.mapIndexedNotNull { index, chapter ->
            (chapter.uploadDate ?: 0L).takeIf { it > 0L }?.let { index to it }
        }
        val newestFirst = if (dated.size >= 2) {
            val firstDate = dated.first().second
            val lastDate = dated.last().second
            if (firstDate != lastDate) {
                firstDate > lastDate
            } else {
                // Same dates: fall back to chapter numbers.
                val numbered = chapters.mapIndexedNotNull { index, chapter ->
                    (chapter.number ?: 0f).takeIf { it > 0f }?.let { index to it }
                }
                if (numbered.size >= 2) {
                    numbered.first().second > numbered.last().second
                } else {
                    // Assume newest-first (Yokai convention).
                    true
                }
            }
        } else {
            val numbered = chapters.mapIndexedNotNull { index, chapter ->
                (chapter.number ?: 0f).takeIf { it > 0f }?.let { index to it }
            }
            if (numbered.size >= 2) {
                numbered.first().second > numbered.last().second
            } else {
                // No dates or numbers: assume newest-first (Yokai convention).
                true
            }
        }
        return if (newestFirst) chapters.reversed() else chapters.toList()
    }

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]"), "")
}