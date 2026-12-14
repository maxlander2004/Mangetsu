package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import yokai.core.migration.migrations.KotatsuDateRepair

class KotatsuDateRepairTest {

    private val now = 1_795_400_000_000L

    @Test
    fun keepsMillisecondValues() {
        assertEquals(1_795_381_437_789L, KotatsuTimestamps.toEpochMillis(1_795_381_437_789L))
    }

    @Test
    fun convertsSecondsToMilliseconds() {
        assertEquals(1_795_381_437_000L, KotatsuTimestamps.toEpochMillis(1_795_381_437L))
    }

    @Test
    fun zeroStaysZero() {
        assertEquals(0L, KotatsuTimestamps.toEpochMillis(0L))
        assertEquals(0L, KotatsuTimestamps.toEpochMillis(-5L))
    }

    @Test
    fun dateAddedIsSaneAfterRepair() {
        // A value written by the broken build: real date multiplied by 1000.
        val broken = 1_795_381_437_789L * 1000L
        assertTrue(KotatsuDateRepair.isFuture(broken, now))
        assertEquals(1_795_381_437_789L, KotatsuDateRepair.fixedDateAdded(broken, now))
    }

    @Test
    fun saneDateAddedIsUntouched() {
        assertFalse(KotatsuDateRepair.isFuture(1_700_000_000_000L, now))
    }

    @Test
    fun dateAddedFallsBackToNowWhenStillWrong() {
        val broken = (now + KotatsuDateRepair.DAY_MS * 5) * 1000L
        assertEquals(now, KotatsuDateRepair.fixedDateAdded(broken, now))
    }

    @Test
    fun existingChaptersAreNotNewerThanDateAdded() {
        assertEquals(100L, KotatsuDateRepair.fixedDateFetch(900L, 100L))
        assertEquals(50L, KotatsuDateRepair.fixedDateFetch(50L, 100L))
    }

    @Test
    fun lastReadUsesTheSameRule() {
        val broken = 1_795_381_437_789L * 1000L
        assertEquals(1_795_381_437_789L, KotatsuDateRepair.fixedLastRead(broken, now))
    }
}
