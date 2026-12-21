package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.data.backup.restore.RestoreCheckpoint
import eu.kanade.tachiyomi.data.backup.restore.RestoreCrashCounts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RestoreCheckpointTest {

    @Test
    fun parsesValidCheckpoint() {
        val state = RestoreCheckpoint.parse("backup.bak\n42\n")
        assertEquals("backup.bak", state?.key)
        assertEquals(42, state?.index)
    }

    @Test
    fun returnsNullForBlankOrMissing() {
        assertNull(RestoreCheckpoint.parse(""))
        assertNull(RestoreCheckpoint.parse("   \n"))
        assertNull(RestoreCheckpoint.parse("backup.bak\n"))
        assertNull(RestoreCheckpoint.parse("backup.bak\nnotanumber"))
    }

    @Test
    fun parsesCrashCounts() {
        val counts = RestoreCrashCounts.parse("1:2\n3:1\n")
        assertEquals(mapOf(1 to 2, 3 to 1), counts)
    }

    @Test
    fun ignoresMalformedCrashCountLines() {
        val counts = RestoreCrashCounts.parse("1:2\nbad\n3:x\n")
        assertEquals(mapOf(1 to 2, 3 to 0), counts)
    }
}
