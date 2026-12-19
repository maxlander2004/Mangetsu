package eu.kanade.tachiyomi.source.kotatsu

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KotatsuFilterStateTest {

    @Test
    fun jsonRoundTrip() {
        val state = KotatsuFilterState(
            sort = "POPULARITY",
            includedTags = setOf("action", "drama"),
            excludedTags = setOf("hentai"),
            states = setOf("ONGOING"),
            contentRatings = setOf("SAFE"),
            yearFrom = 2020,
            yearTo = 2024,
            author = "foo",
        )
        val json = Json.encodeToString(state)
        val back = Json.decodeFromString<KotatsuFilterState>(json)
        assertEquals(state, back)
    }
}
