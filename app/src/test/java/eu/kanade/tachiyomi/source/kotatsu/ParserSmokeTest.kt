package eu.kanade.tachiyomi.source.kotatsu

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl

@OptIn(org.koitharu.kotatsu.parsers.DirectParsersAccess::class)
class ParserSmokeTest {
    @Test
    fun parserBundleIsNotEmpty() {
        assertTrue(ParsersBundleImpl.sources.isNotEmpty())
    }
}