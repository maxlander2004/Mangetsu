package eu.kanade.tachiyomi.source

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SourceIdentityMatcherTest {

    @Test
    fun `same parser name finds the source after an id change`() {
        val stored = SourceIdentity(parserName = "MANGA_READ", title = "Old Title", locale = "en")
        val candidates = listOf(
            SourceCandidate(id = 10, parserName = "OTHER", title = "Old Title", locale = "en"),
            SourceCandidate(id = 20, parserName = "MangaReadParser", title = "New Title", locale = "en"),
        )
        assertEquals(20L, SourceIdentityMatcher.match(stored, candidates)?.id)
    }

    @Test
    fun `same title and locale finds a disabled source`() {
        val stored = SourceIdentity(parserName = "GONE", title = "Lagoon Scans", locale = "en")
        val candidates = listOf(
            SourceCandidate(id = 30, parserName = "LAGOON", title = "Lagoon Scans", locale = "en"),
        )
        assertEquals(30L, SourceIdentityMatcher.match(stored, candidates)?.id)
    }

    @Test
    fun `display name from a backup finds the source`() {
        val stored = SourceIdentity(displayName = "My Site")
        val candidates = listOf(
            SourceCandidate(id = 40, parserName = "SITE", title = "Site", displayName = "My Site"),
        )
        assertEquals(40L, SourceIdentityMatcher.match(stored, candidates)?.id)
    }

    @Test
    fun `unrelated identity is not matched`() {
        val stored = SourceIdentity(parserName = "MANGA_READ", title = "Old Title", locale = "en")
        val candidates = listOf(
            SourceCandidate(id = 50, parserName = "MANGA_SEE", title = "Other", locale = "en"),
        )
        assertNull(SourceIdentityMatcher.match(stored, candidates))
    }

    @Test
    fun `keys ignore case and separators`() {
        assertEquals(
            SourceIdentityMatcher.key("MANGA_READ"),
            SourceIdentityMatcher.key("MangaReadParser"),
        )
    }
}
