package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryUpdateRulesTest {

    private fun candidate(
        index: Int,
        isLocal: Boolean = false,
        isCompleted: Boolean = false,
        unread: Int = 0,
        totalChapters: Int = 10,
        hasRead: Boolean = true,
        alwaysUpdate: Boolean = true,
    ) = LibraryUpdateCandidate(
        index = index,
        isLocal = isLocal,
        isCompleted = isCompleted,
        unread = unread,
        totalChapters = totalChapters,
        hasRead = hasRead,
        alwaysUpdate = alwaysUpdate,
    )

    private val library = listOf(
        candidate(0), // normal, caught up
        candidate(1, unread = 5), // has unread
        candidate(2, isCompleted = true), // completed
        candidate(3, totalChapters = 10, hasRead = false), // not started
        candidate(4, alwaysUpdate = false), // only fetch once
        candidate(5, isLocal = true), // local
    )

    @Test
    fun manualRefreshWithDefaultRestrictionsVisitsEveryNonLocalTitle() {
        val result = LibraryUpdateRules.filter(
            candidates = library,
            restrictions = LibraryUpdateRules.DEFAULT_RESTRICTIONS,
            isAuto = false,
            isManual = true,
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 5), result.toUpdate.map { it.index })
        assertTrue(result.skipped.isEmpty())
    }

    @Test
    fun autoRefreshStillSkipsByRestrictions() {
        val result = LibraryUpdateRules.filter(
            candidates = library,
            restrictions = LibraryUpdateRules.DEFAULT_RESTRICTIONS,
            isAuto = true,
            isManual = false,
        )
        assertEquals(listOf(0), result.toUpdate.map { it.index })
        assertEquals(LibraryUpdateSkipReason.NOT_STARTED, result.skipped[candidate(3, totalChapters = 10, hasRead = false)])
    }

    @Test
    fun localMangaRulesAreUnchanged() {
        val auto = LibraryUpdateRules.filter(
            candidates = library,
            restrictions = LibraryUpdateRules.DEFAULT_RESTRICTIONS,
            isAuto = true,
            isManual = false,
        )
        assertTrue(auto.toUpdate.none { it.isLocal })
        assertTrue(auto.localSkipped.any { it.index == 5 })

        val manual = LibraryUpdateRules.filter(
            candidates = library,
            restrictions = LibraryUpdateRules.DEFAULT_RESTRICTIONS,
            isAuto = false,
            isManual = true,
        )
        assertTrue(manual.toUpdate.any { it.index == 5 })
    }

    @Test
    fun failedChapterFetchStillTriggersCoverRepair() {
        var repaired = false
        runBlocking {
            val result = LibraryUpdateRules.fetchWithCoverRepair(
                fetchChapters = { throw IllegalStateException("HTTP 500") },
                repairCover = { repaired = true },
            )
            assertNull(result)
        }
        assertTrue(repaired)
    }

    @Test
    fun successfulChapterFetchAlsoAllowsCoverRepair() {
        var repaired = false
        runBlocking {
            val result = LibraryUpdateRules.fetchWithCoverRepair(
                fetchChapters = { "ok" },
                repairCover = { repaired = true },
            )
            assertNotNull(result)
        }
        assertTrue(repaired)
    }

    @Test
    fun coverRepairDetection() {
        assertTrue(LibraryUpdateRules.needsCoverRepair(null, true))
        assertTrue(LibraryUpdateRules.needsCoverRepair("/covers/1.jpg", true))
        assertTrue(LibraryUpdateRules.needsCoverRepair("https://example.com/1.jpg", false))
        assertEquals(false, LibraryUpdateRules.needsCoverRepair("https://example.com/1.jpg", true))
    }
}
