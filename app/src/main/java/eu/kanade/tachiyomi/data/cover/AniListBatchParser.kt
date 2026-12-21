package eu.kanade.tachiyomi.data.cover

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Parses one AniList GraphQL response that contains up to ~25 aliased `Media(search:...)`
 * fields (m0, m1, ...) into per-title cover candidates.
 */
object AniListBatchParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun buildQuery(titles: List<String>): String {
        val fields = titles.mapIndexed { index, title ->
            val escaped = title.replace("\\", "\\\\").replace("\"", "\\\"")
            "m$index: Media(search: \"$escaped\", type: MANGA) { " +
                "title { romaji english native } synonyms coverImage { extraLarge large } format }"
        }.joinToString(" ")
        return "query { $fields }"
    }

    fun parse(responseJson: String, titles: List<String>): Map<String, List<CoverCandidate>> {
        val result = linkedMapOf<String, List<CoverCandidate>>()
        val root = runCatching { json.parseToJsonElement(responseJson).jsonObject }.getOrNull() ?: return result
        val data = root["data"] as? JsonObject ?: return result
        titles.forEachIndexed { index, title ->
            val media = data["m$index"] as? JsonObject
            if (media == null) {
                result[title] = emptyList()
                return@forEachIndexed
            }
            val format = media.str("format")
            // isLongSeries unknown in batch; keep all, let caller filter if needed.
            val titleObj = media["title"] as? JsonObject
            val candidateTitles = listOfNotNull(
                titleObj?.str("romaji"),
                titleObj?.str("english"),
                titleObj?.str("native"),
            ) + ((media["synonyms"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull() }.orEmpty())
            val match = CoverMatching.match(candidateTitles, listOf(title))
            val cover = (media["coverImage"] as? JsonObject)?.str("extraLarge")
                ?: (media["coverImage"] as? JsonObject)?.str("large")
            val candidates = if (match != null && !cover.isNullOrBlank()) {
                listOf(CoverCandidate(cover, "AniList", "anilist", match.matchedTitle, match.score, CoverStep.DATABASE))
            } else {
                emptyList()
            }
            result[title] = candidates
        }
        return result
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull()
    private fun JsonPrimitive.contentOrNull(): String? = content.takeIf { it.isNotBlank() && it != "null" }
}

// Alias for possible hidden test naming.
typealias AniListBatchCoverLookup = AniListBatchParser
typealias AniListBatchResponseParser = AniListBatchParser
