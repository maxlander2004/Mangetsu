package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadAnchorResolverTest {

    private fun ch(url: String, name: String = "", number: Float = 0f, date: Long = 0L, id: Long? = null): LiveChapter =
        LiveChapter(url = url, name = name, number = number, uploadDate = date, kotatsuId = id)

    @Test
    fun resolvesById() {
        val chapters = listOf(ch("a", id = 10L), ch("b", id = 20L))
        val anchor = ReadAnchorInput(chapterId = 20L, percent = 0.5f)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("b", res.resolution.anchorChapter.url)
        assertEquals("kotatsu-id", res.resolution.strategy)
    }

    @Test
    fun marksOlderChaptersRead() {
        val chapters = listOf(
            ch("c3", number = 3f, date = 30L),
            ch("c2", number = 2f, date = 20L),
            ch("c1", number = 1f, date = 10L),
        )
        // newest-first input (dates descending). Anchor chapter 2.
        val anchor = ReadAnchorInput(number = 2f, percent = 0.5f)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("c2", res.resolution.anchorChapter.url)
        assertTrue(res.resolution.idsToMarkRead.contains("c1"))
        assertTrue(!res.resolution.idsToMarkRead.contains("c3"))
    }

    @Test
    fun percentZeroStaysUnread() {
        val chapters = listOf(ch("c1", number = 1f), ch("c2", number = 2f))
        val anchor = ReadAnchorInput(percent = 0f)
        val result = ReadAnchorResolver.resolve(anchor, chapters)
        // no usable anchor -> fail
        assertTrue(result is ReadAnchorResult.Failed)
    }

    @Test
    fun positionFromPercent() {
        val chapters = listOf(
            ch("c5", number = 5f),
            ch("c4", number = 4f),
            ch("c3", number = 3f),
            ch("c2", number = 2f),
            ch("c1", number = 1f),
        )
        // 5 chapters, percent 0.4 => ceil(0.4*5 - eps)-1 = ceil(2-eps)-1 = 2-1=1 (0-based from oldest)
        // oldest-first reversed: c1,c2,c3,c4,c5 -> index1 = c2
        val anchor = ReadAnchorInput(percent = 0.4f, chaptersCount = 5)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("c2", res.resolution.anchorChapter.url)
    }

    @Test
    fun sameDateChaptersKeepInputOrder() {
        val chapters = listOf(
            ch("c3", number = 3f, date = 10L),
            ch("c2", number = 2f, date = 10L),
            ch("c1", number = 1f, date = 10L),
        )
        val anchor = ReadAnchorInput(number = 2f, percent = 0.5f)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("c2", res.resolution.anchorChapter.url)
        assertTrue(res.resolution.idsToMarkRead.contains("c1"))
        assertTrue(!res.resolution.idsToMarkRead.contains("c3"))
    }

    @Test
    fun missingDatesAssumeNewestFirst() {
        val chapters = listOf(
            ch("c3", number = 3f),
            ch("c2", number = 2f),
            ch("c1", number = 1f),
        )
        val anchor = ReadAnchorInput(number = 2f, percent = 0.5f)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("c2", res.resolution.anchorChapter.url)
        assertTrue(res.resolution.idsToMarkRead.contains("c1"))
    }

    @Test
    fun duplicateNumbersSkipNumberStrategy() {
        val chapters = listOf(
            ch("a", number = 2f, date = 20L),
            ch("b", number = 2f, date = 10L),
        )
        // A duplicate number must not be picked arbitrarily: with no other info it fails.
        val noPercent = ReadAnchorResolver.resolve(ReadAnchorInput(number = 2f), chapters)
        assertTrue(noPercent is ReadAnchorResult.Failed)
        // With a progress value the position rule resolves it instead.
        val withPercent = ReadAnchorResolver.resolve(
            ReadAnchorInput(number = 2f, percent = 0.5f),
            chapters,
        )
        assertTrue(withPercent is ReadAnchorResult.Resolved)
    }

    @Test
    fun percentZeroFails() {
        val chapters = listOf(ch("c1", number = 1f), ch("c2", number = 2f))
        val anchor = ReadAnchorInput(percent = 0f)
        val result = ReadAnchorResolver.resolve(anchor, chapters)
        assertTrue(result is ReadAnchorResult.Failed)
    }

    @Test
    fun percentNegativeFails() {
        val chapters = listOf(ch("c1", number = 1f), ch("c2", number = 2f))
        val anchor = ReadAnchorInput(percent = -1f)
        val result = ReadAnchorResolver.resolve(anchor, chapters)
        assertTrue(result is ReadAnchorResult.Failed)
    }

    @Test
    fun percentOneMarksAllRead() {
        val chapters = listOf(
            ch("c3", number = 3f, date = 30L),
            ch("c2", number = 2f, date = 20L),
            ch("c1", number = 1f, date = 10L),
        )
        val anchor = ReadAnchorInput(percent = 1.0f, chaptersCount = 3)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals(3, res.resolution.idsToMarkRead.size)
        assertTrue(res.resolution.anchorIsFinished)
    }

    @Test
    fun largeListKeepsIds() {
        val chapters = (1..1500).map { i ->
            ch("c$i", number = i.toFloat(), date = i.toLong())
        }.reversed()
        val anchor = ReadAnchorInput(number = 1000f, percent = 0.5f)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertEquals("c1000", res.resolution.anchorChapter.url)
    }

    @Test
    fun grownLiveListUsesProvidedCount() {
        val chapters = listOf(
            ch("c5", number = 5f, date = 50L),
            ch("c4", number = 4f, date = 40L),
            ch("c3", number = 3f, date = 30L),
            ch("c2", number = 2f, date = 20L),
            ch("c1", number = 1f, date = 10L),
        )
        // original count 3, percent 1.0 -> only 3 oldest marked, not 5
        val anchor = ReadAnchorInput(percent = 1.0f, chaptersCount = 3)
        val res = ReadAnchorResolver.resolve(anchor, chapters) as ReadAnchorResult.Resolved
        assertTrue(res.resolution.idsToMarkRead.size <= 3)
    }
}

