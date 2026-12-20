package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverProposalTest {

    private fun candidate(score: Double, url: String = "https://example.com/$score.jpg") =
        CoverProposalCandidate(url, "MangaDex", "Solo Leveling", score, "mangadex")

    @Test
    fun exactMatchesAreAppliedAndOthersWaitForReview() {
        val (auto, review) = CoverProposalRules.split(
            listOf(candidate(1.0), candidate(0.85), candidate(0.5)),
        )
        assertEquals(1, auto.size)
        assertEquals(2, review.size)
    }

    @Test
    fun nothingWeakIsAppliedWithoutATap() {
        val proposals = listOf(
            CoverProposal(1L, "Weak", listOf(candidate(0.5))),
            CoverProposal(2L, "Close", listOf(candidate(0.83))),
        )
        assertEquals(listOf(2L), CoverProposalRules.acceptAllBest(proposals).map { it.mangaId })
    }

    @Test
    fun bestCandidateWins() {
        val proposal = CoverProposal(1L, "Title", listOf(candidate(0.6), candidate(0.9), candidate(0.7)))
        assertEquals(0.9, CoverProposalRules.best(proposal)!!.score)
    }

    @Test
    fun proposalsSurviveEncodeAndDecode() {
        val data = CoverProposalData(
            state = CoverRunState.STOPPED,
            total = 12,
            checkedIds = setOf(1L, 2L),
            proposals = listOf(
                CoverProposal(
                    mangaId = 1L,
                    title = "Alien vs. Captain America",
                    candidates = listOf(candidate(0.8), candidate(0.6, "https://example.com/b.jpg")),
                ),
            ),
            updatedAt = 9L,
        )
        val decoded = CoverProposalStore.decode(CoverProposalStore.encode(data))
        assertEquals(data.state, decoded.state)
        assertEquals(data.checkedIds, decoded.checkedIds)
        assertEquals(1, decoded.proposals.size)
        assertEquals("Alien vs. Captain America", decoded.proposals.first().title)
        assertEquals(2, decoded.proposals.first().candidates.size)
    }

    @Test
    fun emptyProposalsAreDroppedOnDecode() {
        val data = CoverProposalData(proposals = listOf(CoverProposal(1L, "No covers", emptyList())))
        val decoded = CoverProposalStore.decode(CoverProposalStore.encode(data))
        assertTrue(decoded.proposals.isEmpty())
        assertFalse(decoded.proposals.any { it.mangaId == 1L })
    }
}
