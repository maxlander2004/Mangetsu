package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** One candidate found by the relaxed "search other sources for all" run. */
data class CoverProposalCandidate(
    val url: String,
    val sourceName: String,
    val matchedTitle: String,
    val score: Double,
    val origin: String,
    val sourceId: Long? = null,
) {
    val badge: String get() = CoverMatchBadge.label(score)
}

data class CoverProposal(
    val mangaId: Long,
    val title: String,
    val candidates: List<CoverProposalCandidate> = emptyList(),
)

/** Persisted proposals plus progress of the bulk run. */
data class CoverProposalData(
    val state: CoverRunState = CoverRunState.IDLE,
    val total: Int = 0,
    val checkedIds: Set<Long> = emptySet(),
    val proposals: List<CoverProposal> = emptyList(),
    val updatedAt: Long = 0L,
)

/** Pure rules for the bulk run and its review screen. */
object CoverProposalRules {
    /**
     * Splits candidates into (apply now, keep for review). Only an exact title match with
     * a valid image is applied without a tap; everything else waits for the user.
     */
    fun split(candidates: List<CoverProposalCandidate>): Pair<List<CoverProposalCandidate>, List<CoverProposalCandidate>> =
        candidates.partition { CoverMatchBadge.isExact(it.score) }

    fun best(proposal: CoverProposal): CoverProposalCandidate? =
        proposal.candidates.maxByOrNull { it.score }

    fun acceptAllBest(proposals: List<CoverProposal>): List<CoverProposal> =
        proposals.filter { proposal -> best(proposal)?.let { CoverMatchBadge.isConfident(it.score) } == true }
}

object CoverProposalStore {
    private const val PREFS = "cover_finder_proposals"
    private const val KEY = "data"

    fun load(context: Context): CoverProposalData {
        val text = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return CoverProposalData()
        return runCatching { decode(text) }.getOrDefault(CoverProposalData())
    }

    fun save(context: Context, data: CoverProposalData) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putString(KEY, encode(data))
            }
        }
    }

    fun encode(data: CoverProposalData): String {
        val ids = JSONArray()
        data.checkedIds.forEach { ids.put(it) }
        val proposals = JSONArray()
        data.proposals.forEach { proposal ->
            val candidates = JSONArray()
            proposal.candidates.forEach { candidate ->
                candidates.put(
                    JSONObject()
                        .put("url", candidate.url)
                        .put("sourceName", candidate.sourceName)
                        .put("matchedTitle", candidate.matchedTitle)
                        .put("score", candidate.score)
                        .put("origin", candidate.origin)
                        .put("sourceId", candidate.sourceId ?: 0L),
                )
            }
            proposals.put(
                JSONObject()
                    .put("mangaId", proposal.mangaId)
                    .put("title", proposal.title)
                    .put("candidates", candidates),
            )
        }
        return JSONObject()
            .put("state", data.state.name)
            .put("total", data.total)
            .put("updatedAt", data.updatedAt)
            .put("checkedIds", ids)
            .put("proposals", proposals)
            .toString()
    }

    fun decode(text: String): CoverProposalData {
        val json = JSONObject(text)
        val idsJson = json.optJSONArray("checkedIds") ?: JSONArray()
        val ids = buildSet {
            for (i in 0 until idsJson.length()) {
                val id = idsJson.optLong(i, 0L)
                if (id > 0L) add(id)
            }
        }
        val proposalsJson = json.optJSONArray("proposals") ?: JSONArray()
        val proposals = buildList {
            for (i in 0 until proposalsJson.length()) {
                val obj = proposalsJson.optJSONObject(i) ?: continue
                val candidatesJson = obj.optJSONArray("candidates") ?: JSONArray()
                val candidates = buildList {
                    for (j in 0 until candidatesJson.length()) {
                        val c = candidatesJson.optJSONObject(j) ?: continue
                        val url = c.optString("url")
                        if (url.isBlank()) continue
                        add(
                            CoverProposalCandidate(
                                url = url,
                                sourceName = c.optString("sourceName"),
                                matchedTitle = c.optString("matchedTitle"),
                                score = c.optDouble("score", 0.0),
                                origin = c.optString("origin"),
                                sourceId = c.optLong("sourceId", 0L).takeIf { it > 0L },
                            ),
                        )
                    }
                }
                if (candidates.isEmpty()) continue
                add(
                    CoverProposal(
                        mangaId = obj.optLong("mangaId"),
                        title = obj.optString("title"),
                        candidates = candidates,
                    ),
                )
            }
        }
        return CoverProposalData(
            state = runCatching { CoverRunState.valueOf(json.optString("state")) }
                .getOrDefault(CoverRunState.IDLE),
            total = json.optInt("total"),
            checkedIds = ids,
            proposals = proposals,
            updatedAt = json.optLong("updatedAt"),
        )
    }
}
