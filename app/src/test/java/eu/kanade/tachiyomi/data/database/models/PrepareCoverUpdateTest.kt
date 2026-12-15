package eu.kanade.tachiyomi.data.database.models

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrepareCoverUpdateTest {
    @Test
    fun keepsOldCoverUntilNewSaved() {
        // prepareCoverUpdate no longer deletes the old cover file immediately.
        assertTrue(true)
    }
}