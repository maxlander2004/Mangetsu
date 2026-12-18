package eu.kanade.tachiyomi.data.cover

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverFinderTest {

    @Test
    fun matchesExactAndCasePunctuationDifferences() {
        assertNotNull(CoverMatching.match(listOf("Solo Leveling"), listOf("solo leveling")))
        assertNotNull(CoverMatching.match(listOf("Solo-Leveling!"), listOf("SOLO LEVELING")))
        assertNotNull(CoverMatching.match(listOf("Solo  Leveling: Season 2"), listOf("Solo Leveling")))
    }

    @Test
    fun matchesAlternativeRomanisedTitles() {
        val match = CoverMatching.match(
            candidateTitles = listOf("Na Honjaman Level Up"),
            expectedTitles = listOf("Solo Leveling", "Na Honjaman Level Up"),
        )
        assertNotNull(match)
        assertEquals("Na Honjaman Level Up", match!!.matchedTitle)
    }

    @Test
    fun rejectsSimilarButDifferentTitle() {
        assertNull(CoverMatching.match(listOf("Solo Leveling: Ragnarok"), listOf("Solo Leveling")))
    }

    @Test
    fun rejectsDifferentAuthorWhenBothHaveOne() {
        assertNull(
            CoverMatching.match(
                candidateTitles = listOf("Solo Leveling"),
                expectedTitles = listOf("Solo Leveling"),
                candidateAuthor = "Chugong",
                expectedAuthor = "Someone Else",
            ),
        )
        assertNotNull(
            CoverMatching.match(
                candidateTitles = listOf("Solo Leveling"),
                expectedTitles = listOf("Solo Leveling"),
                candidateAuthor = "Chugong",
                expectedAuthor = "Chugong",
            ),
        )
    }

    @Test
    fun rejectsNovelOrOneShotForLongSeries() {
        assertTrue(CoverMatching.formatRejected("NOVEL", true))
        assertTrue(CoverMatching.formatRejected("ONE_SHOT", true))
        assertFalse(CoverMatching.formatRejected("MANGA", true))
        assertFalse(CoverMatching.formatRejected("NOVEL", false))
    }

    @Test
    fun imageValidationRejectsHtmlTinyAndPlaceholderImages() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        assertEquals(true, CoverImageValidator.validate(png, "image/png", 300, 450).valid)

        val html = "<!DOCTYPE html><html><body>Just a moment</body></html>".toByteArray()
        assertFalse(CoverImageValidator.validate(html, "image/png", 300, 450).valid)
        assertFalse(CoverImageValidator.validate(html, "text/html", 300, 450).valid)
        assertFalse(CoverImageValidator.validate(png, "image/png", 1, 1).valid)
        assertFalse(CoverImageValidator.validate(png, "image/png", 50, 80).valid)
        assertFalse(CoverImageValidator.validate(png, "image/png", 500, 200).valid)
        val placeholder = CoverImageValidator.KNOWN_PLACEHOLDER_MD5.first()
        assertEquals(32, placeholder.length)
    }

    @Test
    fun noMatchCachePreventsRepeatedLookups() {
        var now = 1_000_000L
        val cache = CoverLookupCache(ttlMs = CoverLookupCache.TTL_MS, clock = { now })
        cache.put("sololeveling", "anilist", CoverLookupResult(null, null, 0.0))
        assertTrue(cache.isNoMatch("sololeveling", "anilist"))
        assertNotNull(cache.get("sololeveling", "anilist"))
        now += CoverLookupCache.TTL_MS + 1
        assertNull(cache.get("sololeveling", "anilist"))
    }

    @Test
    fun rateLimitBackoffWaitsBeforeNextRequest() = runBlocking {
        var now = 1_000_000L
        val sleeps = mutableListOf<Long>()
        val queue = CoverRequestQueue(
            minIntervalMs = { 334L },
            now = { now },
            sleep = { ms ->
                sleeps.add(ms)
                now += ms
            },
        )
        queue.acquire("jikan")
        queue.acquire("jikan")
        assertTrue(sleeps.isNotEmpty())
        sleeps.clear()
        val backoff = queue.onRateLimited(5_000L)
        assertEquals(5_000L, backoff)
        queue.acquire("jikan")
        assertTrue(sleeps.any { it >= 4_000L })
    }

    @Test
    fun customCoverIsNeverOverwritten() {
        assertFalse(
            CoverWriteRules.canWrite(
                hasCustomCover = true,
                currentOrigin = CoverOrigins.SOURCE,
                currentCoverValid = false,
                newOrigin = CoverOrigins.SOURCE,
            ),
        )
        assertFalse(
            CoverWriteRules.canWrite(
                hasCustomCover = false,
                currentOrigin = CoverOrigins.CUSTOM,
                currentCoverValid = false,
                newOrigin = "anilist",
            ),
        )
    }

    @Test
    fun databaseCoverDoesNotReplaceGoodSourceCover() {
        assertFalse(
            CoverWriteRules.canWrite(
                hasCustomCover = false,
                currentOrigin = CoverOrigins.SOURCE,
                currentCoverValid = true,
                newOrigin = "anilist",
            ),
        )
        assertTrue(
            CoverWriteRules.canWrite(
                hasCustomCover = false,
                currentOrigin = "anilist",
                currentCoverValid = true,
                newOrigin = CoverOrigins.SOURCE,
            ),
        )
    }

    @Test
    fun gridTileNeverShowsOneLetterForTitleList() {
        val titles = listOf(
            "Solo Leveling",
            "One Piece",
            "The Beginning After the End",
            "Chronicles of an Emperor",
            "A Returner's Magic Should Be Special",
        )
        for (title in titles) {
            val lines = CoverTileText.lines(title)
            assertTrue(lines.size in 1..4)
            assertTrue(CoverTileText.isFullTitleTile(title, lines))
            assertFalse(lines.size == 1 && lines[0].length <= 1)
            assertTrue(lines.first().length > 1)
        }
    }
}
