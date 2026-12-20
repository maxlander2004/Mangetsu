package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverSearchQueriesTest {

    @Test
    fun subtitleAndShortFormsAreProposed() {
        val title = "Concept Grasping Magic Genius: Side Story"
        assertEquals("Concept Grasping Magic Genius", CoverSearchQueries.titleWithoutSuffix(title))
        assertEquals("Concept Grasping Magic", CoverSearchQueries.firstWords(title, 3))
        assertNull(CoverSearchQueries.titleWithoutSuffix("Black Resume"))
        assertNull(CoverSearchQueries.firstWords("Black Resume", 3))
    }

    @Test
    fun variantsUseTitleThenAlternativeThenShortForm() {
        val variants = CoverSearchQueries.variants(
            "Cast as the Murderer",
            listOf("Murderer's Cast"),
            3,
        )
        assertEquals("Cast as the Murderer", variants.first())
        assertTrue(variants.contains("Murderer's Cast"))
        assertEquals(3, variants.size)
    }

    @Test
    fun chipsDoNotRepeatTheTitle() {
        val chips = CoverSearchQueries.chips("Blood Griffin", listOf("Blood Griffin", "Griffin of Blood"))
        assertFalse(chips.contains("Blood Griffin"))
        assertTrue(chips.contains("Griffin of Blood"))
    }

    @Test
    fun editingTheQueryChangesTheSearchWords() {
        assertEquals("Copper head", CoverSearchQueries.effectiveQuery("Copper head", "Copperhead"))
        assertEquals("Copperhead", CoverSearchQueries.effectiveQuery("   ", "Copperhead"))
    }

    @Test
    fun sourceSelectionIsRespected() {
        val all = listOf("source:1" to "AquaManga", "source:2" to "MangaFire", "db:anilist" to "AniList")
        val selected = setOf("source:2", "db:anilist")
        val filtered = CoverSearchQueries.selectedSources(all, selected) { it.first }
        assertEquals(listOf("source:2", "db:anilist"), filtered.map { it.first })
    }

    @Test
    fun matchBadgesShowExactCloseAndWeak() {
        assertEquals("exact", CoverMatchBadge.label(1.0))
        assertEquals("close", CoverMatchBadge.label(0.85))
        assertEquals("weak", CoverMatchBadge.label(0.5))
        assertTrue(CoverMatchBadge.isConfident(0.85))
        assertFalse(CoverMatchBadge.isConfident(0.5))
    }
}
