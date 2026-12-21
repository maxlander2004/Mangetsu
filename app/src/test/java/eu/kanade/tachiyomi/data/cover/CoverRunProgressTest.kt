package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverRunProgressTest {

    @Test
    fun resumeSkipsCheckedTitlesOnly() {
        val all = listOf(1L, 2L, 3L, 4L, 5L)
        val checked = setOf(1L, 2L, 3L)
        assertEquals(listOf(4L, 5L), CoverRunRules.pendingIds(all, checked, resume = true))
    }

    @Test
    fun newRunStartsFromTheBeginning() {
        val all = listOf(1L, 2L, 3L)
        assertEquals(all, CoverRunRules.pendingIds(all, setOf(1L, 2L), resume = false))
    }

    @Test
    fun stopThenResumeKeepsTheSameCheckedSet() {
        var progress = CoverRunProgress(
            state = CoverRunState.RUNNING,
            total = 10,
            checkedIds = setOf(1L, 2L, 3L),
        )
        progress = CoverRunRules.stopped(progress, now = 100L)
        assertEquals(CoverRunState.STOPPED, progress.state)
        assertTrue(progress.canResume())
        assertEquals(3, progress.checked)
        assertEquals(listOf(4L, 5L, 6L), CoverRunRules.pendingIds(listOf(1L, 2L, 3L, 4L, 5L, 6L), progress.checkedIds, resume = true))
        val finished = CoverRunRules.finished(progress, total = 10, now = 200L)
        assertEquals(CoverRunState.FINISHED, finished.state)
    }

    @Test
    fun stoppedSummarySaysWhereItStopped() {
        val progress = CoverRunProgress(
            state = CoverRunState.STOPPED,
            total = 1027,
            checkedIds = (1L..240L).toSet(),
            ownSource = 126,
            otherSources = 90,
            databases = 12,
        )
        val text = progress.summary(missing = 12)
        assertTrue(text.contains("Stopped at 240 of 1027"))
        assertTrue(text.contains("Still missing: 12"))
    }

    @Test
    fun finishedSummaryShowsAllNumbers() {
        val progress = CoverRunProgress(
            state = CoverRunState.FINISHED,
            total = 1027,
            checkedIds = (1L..1027L).toSet(),
            ownSource = 800,
            otherSources = 150,
            databases = 50,
        )
        val text = progress.summary(missing = 27)
        assertTrue(text.contains("Checked 1027 of 1027"))
        assertTrue(text.contains("own source 800"))
        assertTrue(text.contains("Still missing: 27"))
    }

    @Test
    fun cannotResumeWhenNothingWasChecked() {
        assertFalse(CoverRunProgress(state = CoverRunState.STOPPED, total = 5).canResume())
        assertFalse(CoverRunProgress(state = CoverRunState.IDLE, total = 5, checkedIds = setOf(1L)).canResume())
    }

    @Test
    fun progressSurvivesEncodeAndDecode() {
        val original = CoverRunProgress(
            state = CoverRunState.STOPPED,
            total = 240,
            checkedIds = setOf(5L, 7L, 9L),
            ownSource = 120,
            otherSources = 80,
            databases = 10,
            startedAt = 11L,
            updatedAt = 22L,
        )
        val decoded = CoverFinderProgressStore.decode(CoverFinderProgressStore.encode(original))
        assertEquals(original, decoded)
    }
}
