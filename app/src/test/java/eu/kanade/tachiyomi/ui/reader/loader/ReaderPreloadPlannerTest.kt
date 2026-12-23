package eu.kanade.tachiyomi.ui.reader.loader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReaderPreloadPlannerTest {
    @Test
    fun `preloads all remaining pages normally`() {
        assertEquals(99, ReaderPreloadPlanner.pagesToPreload(100, 0, false))
        assertEquals(0, ReaderPreloadPlanner.pagesToPreload(100, 99, false))
    }

    @Test
    fun `caps to one page with data saver`() {
        assertEquals(1, ReaderPreloadPlanner.pagesToPreload(100, 0, true))
    }
}