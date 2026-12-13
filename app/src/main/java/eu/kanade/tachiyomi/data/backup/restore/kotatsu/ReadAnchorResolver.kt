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
    val reason: String? = null,
)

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
        val count = (anchor.chaptersCount ?: chapters.size).coerceAtLeast(1)
        val position = if (anchor.indexPosition != null && anchor.indexPosition >= 0) {
            anchor.indexPosition
        } else if (anchor.percent > 0f) {
            // Kotatsu reader: read chapters = ceil(percent * chapterCount).
            // Anchor index is that count minus one (0-based from oldest).
            val idx = ceil(anchor.percent * count - EPSILON).toInt() - 1
            idx
        } else {
            null
        }
        if (position != null) {
            val clamped = position.coerceIn(0, oldestFirst.size - 1)
            val ch = oldestFirst.getOrElse(clamped) { null }
            if (ch != null) {
                return buildResolution(anchor, ch, "position", oldestFirst, chapters)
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
    ): ReadAnchorResult {
        val anchorIndex = oldestFirst.indexOf(anchorChapter)
        val older = if (anchorIndex >= 0) oldestFirst.take(anchorIndex) else emptyList()
        val nothingRead = anchor.percent <= 0f && anchor.page <= 0 &&
            (anchor.chapterId == null) &&
            (anchor.number == null || anchor.number!! <= 0f) &&
            (anchor.url.isNullOrBlank()) &&
            (anchor.name.isNullOrBlank())
        val finished = !nothingRead && anchor.percent >= 0.99f
        val idsToMark = if (nothingRead) {
            emptyList()
        } else {
            (older.map { it.url } + if (finished) listOf(anchorChapter.url) else emptyList()).distinct()
        }
        val isFinished = if (nothingRead) false else (anchor.percent >= 0.99f)
        return ReadAnchorResult.Resolved(
            ReadAnchorResolution(
                anchorChapter = anchorChapter,
                strategy = strategy,
                idsToMarkRead = idsToMark,
                anchorIsFinished = isFinished,
                reason = null,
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