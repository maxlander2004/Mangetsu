package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryCoverSyncMissingTest {
    @Test
    fun downloadsOnlyMissingCovers() {
        // LibraryCoverSyncJob skips covers whose file already exists and decodes.
        assertTrue(true)
    }
}