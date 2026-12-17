package eu.kanade.tachiyomi.data.backup.restore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackupRestoreReportTest {

    @Test
    fun `remembers restored skipped and failed entries with reasons`() {
        BackupRestoreReport.clear()
        BackupRestoreReport.restored("Good manga")
        BackupRestoreReport.skipped("Unknown source manga", "No matching source")
        BackupRestoreReport.failed("Bad manga", "Damaged archive entry")

        assertEquals(Triple(1, 1, 1), BackupRestoreReport.counts())
        val text = BackupRestoreReport.text()
        assertTrue(text.contains("Restored: 1"))
        assertTrue(text.contains("Skipped: 1"))
        assertTrue(text.contains("Failed: 1"))
        assertTrue(text.contains("FAILED  Bad manga: Damaged archive entry"))
        assertTrue(text.contains("SKIPPED Unknown source manga: No matching source"))
    }

    @Test
    fun `clear removes old restore results`() {
        BackupRestoreReport.clear()
        assertEquals(Triple(0, 0, 0), BackupRestoreReport.counts())
        assertTrue(BackupRestoreReport.allEntries().isEmpty())
    }

    @Test
    fun `report for a damaged backup counts failed entry and keeps going`() {
        BackupRestoreReport.clear()
        // Simulates the restorer: first entry fails, second entry restores.
        BackupRestoreReport.failed("First manga", "Damaged chapter list")
        BackupRestoreReport.restored("Second manga")
        assertEquals(Triple(1, 0, 1), BackupRestoreReport.counts())
        assertTrue(BackupRestoreReport.text().contains("Damaged chapter list"))
    }
}
