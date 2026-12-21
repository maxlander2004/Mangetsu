package eu.kanade.tachiyomi.data.cover

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Public keyless metadata lookups, in this order: AniList, MangaDex, Kitsu, Jikan.
 * Results (including "no match") are cached for 30 days. Requests use one queue with
 * rate-limit back-off. Only the public title text is sent.
 */
class PublicCoverLookup(
    private val network: NetworkHelper,
    private val store: CoverLookupStore?,
    private val cache: CoverLookupCache = CoverLookupCache(),
    private val queue: CoverRequestQueue = CoverRequestQueue(),
    private val client: OkHttpClient = network.client,
    private val requestTimeoutMs: Long = 6_000L,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class LookupQuery(
        val title: String,
        val altTitles: List<String>,
        val author: String?,
        val isLongSeries: Boolean,
        /** Manual search uses a lower threshold so weak matches are shown too. */
        val threshold: Double = CoverMatching.MIN_SIMILARITY,
        val limit: Int = 5,
    )

    /** Batched AniList lookup for many titles in one GraphQL request. */
    suspend fun lookupAniListBatch(titles: List<String>): Map<String, List<CoverCandidate>> {
        if (titles.isEmpty()) return emptyMap()
        val batchTitles = titles.take(25)
        val body = buildJsonObject {
            put("query", AniListBatchParser.buildQuery(batchTitles))
        }.toString()
        val request = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
            .build()
        return try {
            queue.acquire("anilist")
            val response = withTimeoutOrNull(requestTimeoutMs) {
                runCatching { client.newCall(request).await() }.getOrNull()
            } ?: return batchTitles.associateWith { emptyList() }
            response.use { res ->
                if (!res.isSuccessful) return batchTitles.associateWith { emptyList() }
                val text = res.body?.string() ?: return batchTitles.associateWith { emptyList() }
                AniListBatchParser.parse(text, batchTitles)
            }
        } catch (e: Throwable) {
            batchTitles.associateWith { emptyList() }
        }
    }

    /**
     * MangaDex, Kitsu and Jikan for one title. AniList is left out here because it is asked
     * for many titles in one [lookupAniListBatch] request instead.
     */
    suspend fun lookupOtherDatabases(query: LookupQuery): List<CoverCandidate> {
        val result = mutableListOf<CoverCandidate>()
        result += lookupMangaDex(query)
        result += lookupKitsu(query)
        result += lookupJikan(query)
        return result
    }

    /** Returns all matched candidates from the four databases, without downloading their images. */
    suspend fun lookupAll(query: LookupQuery): List<CoverCandidate> {
        val result = mutableListOf<CoverCandidate>()
        result += lookupAniList(query)
        result += lookupMangaDex(query)
        result += lookupKitsu(query)
        result += lookupJikan(query)
        return result
    }

    /** The three-letter key used by the manual screen for one database. */
    suspend fun search(source: String, query: LookupQuery): List<CoverCandidate> = when (source) {
        "anilist" -> lookupAniList(query)
        "mangadex" -> lookupMangaDex(query)
        "kitsu" -> lookupKitsu(query)
        "jikan" -> lookupJikan(query)
        else -> emptyList()
    }

    /** One database search with the manual threshold, for the picker. */
    suspend fun searchDatabase(source: String, query: LookupQuery): List<CoverCandidate> =
        search(source, query.copy(threshold = CoverMatchBadge.MANUAL_THRESHOLD, limit = 12))

    private fun expectedTitles(query: LookupQuery) = listOf(query.title) + query.altTitles

    private suspend fun cached(source: String, query: LookupQuery, fetch: suspend () -> List<CoverCandidate>): List<CoverCandidate> {
        val key = CoverMatching.titleKey(query.title)
        val memory = cache.get(key, source)
        if (memory != null) {
            // A weak manual-search result must never be reused by an automatic lookup.
            if (memory.score < query.threshold) return emptyList()
            return listOfNotNull(memory.url?.let { url ->
                CoverCandidate(
                    url = url,
                    sourceName = sourceLabel(source),
                    origin = source,
                    matchedTitle = memory.matchedTitle.orEmpty(),
                    score = memory.score,
                    step = CoverStep.DATABASE,
                )
            })
        }
        val stored = store?.find(key, source)?.takeIf {
            System.currentTimeMillis() - it.fetchedAt <= CoverLookupCache.TTL_MS
        }
        if (stored != null) {
            if (stored.score >= query.threshold) {
                val lookup = CoverLookupResult(stored.url, stored.matchedTitle, stored.score)
                cache.put(key, source, lookup)
                return listOfNotNull(stored.url?.let { url ->
                    CoverCandidate(url, sourceLabel(source), source, stored.matchedTitle.orEmpty(), stored.score, CoverStep.DATABASE)
                })
            }
            // Stored result is too weak for this lookup: search again below.
        }
        val fetched = try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.w(e) { "Cover lookup failed for $source" }
            return emptyList()
        }
        val best = fetched.maxByOrNull { it.score }
        if (best != null) {
            val lookup = CoverLookupResult(best.url, best.matchedTitle, best.score)
            cache.put(key, source, lookup)
            store?.upsert(key, source, lookup)
            return fetched
        }
        val noMatch = CoverLookupResult(null, null, 0.0)
        cache.put(key, source, noMatch)
        store?.upsert(key, source, noMatch)
        return emptyList()
    }

    private fun sourceLabel(source: String) = when (source) {
        "anilist" -> "AniList"
        "mangadex" -> "MangaDex"
        "kitsu" -> "Kitsu"
        "jikan" -> "MyAnimeList"
        else -> source
    }

    private suspend fun lookupAniList(query: LookupQuery): List<CoverCandidate> = cached("anilist", query) {
        val body = buildJsonObject {
            put(
                "query",
                "query (\$search: String) { Media(search: \$search, type: MANGA) { " +
                    "title { romaji english native } synonyms coverImage { extraLarge large } format } }",
            )
            put("variables", buildJsonObject { put("search", query.title) })
        }.toString()
        val request = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
            .build()
        val root = requestJson("anilist", request)
        val media = root.obj("data")?.obj("Media") ?: return@cached emptyList()
        val format = media.str("format")
        if (CoverMatching.formatRejected(format, query.isLongSeries)) return@cached emptyList()
        val title = media.obj("title")
        val titles = listOfNotNull(title?.str("romaji"), title?.str("english"), title?.str("native")) +
            (media["synonyms"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull() }.orEmpty()
        val match = CoverMatching.match(titles, expectedTitles(query), threshold = query.threshold)
            ?: return@cached emptyList()
        val cover = media.obj("coverImage")?.str("extraLarge") ?: media.obj("coverImage")?.str("large")
            ?: return@cached emptyList()
        listOf(CoverCandidate(cover, "AniList", "anilist", match.matchedTitle, match.score, CoverStep.DATABASE))
    }

    private suspend fun lookupMangaDex(query: LookupQuery): List<CoverCandidate> = cached("mangadex", query) {
        val url = "https://api.mangadex.org/manga".toHttpUrl().newBuilder()
            .addQueryParameter("title", query.title)
            .addQueryParameter("limit", query.limit.toString())
            .addQueryParameter("includes[]", "cover_art")
            .addQueryParameter("includes[]", "author")
            .addQueryParameter("contentRating[]", "safe")
            .addQueryParameter("contentRating[]", "suggestive")
            .addQueryParameter("contentRating[]", "erotica")
            .addQueryParameter("contentRating[]", "pornographic")
            .build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val root = requestJson("mangadex", request)
        val data = (root["data"] as? JsonArray) ?: return@cached emptyList()
        val result = mutableListOf<CoverCandidate>()
        for (element in data) {
            val manga = element as? JsonObject ?: continue
            val attrs = manga.obj("attributes") ?: continue
            val titles = mutableListOf<String>()
            attrs.obj("title")?.values?.forEach { value -> (value as? JsonPrimitive)?.contentOrNull()?.let(titles::add) }
            (attrs["altTitles"] as? JsonArray)?.forEach { alt ->
                (alt as? JsonObject)?.values?.forEach { value -> (value as? JsonPrimitive)?.contentOrNull()?.let(titles::add) }
            }
            val relationships = (manga["relationships"] as? JsonArray).orEmpty()
            var coverFile: String? = null
            val authors = mutableListOf<String>()
            relationships.forEach { relElement ->
                val rel = relElement as? JsonObject ?: return@forEach
                when (rel.str("type")) {
                    "cover_art" -> coverFile = rel.obj("attributes")?.str("fileName")
                    "author" -> rel.obj("attributes")?.str("name")?.let(authors::add)
                }
            }
            val match = CoverMatching.match(
                candidateTitles = titles,
                expectedTitles = expectedTitles(query),
                candidateAuthor = authors.takeIf { it.isNotEmpty() }?.joinToString(", "),
                expectedAuthor = query.author,
                threshold = query.threshold,
            ) ?: continue
            val id = manga.str("id") ?: continue
            val file = coverFile ?: continue
            val coverUrl = "https://uploads.mangadex.org/covers/$id/$file"
            result += CoverCandidate(coverUrl, "MangaDex", "mangadex", match.matchedTitle, match.score, CoverStep.DATABASE)
        }
        result.sortedByDescending { it.score }
    }

    private suspend fun lookupKitsu(query: LookupQuery): List<CoverCandidate> = cached("kitsu", query) {
        val url = "https://kitsu.io/api/edge/manga".toHttpUrl().newBuilder()
            .addQueryParameter("filter[text]", query.title)
            .addQueryParameter("page[limit]", query.limit.toString())
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.api+json")
            .header("User-Agent", network.defaultUserAgent)
            .build()
        val root = requestJson("kitsu", request)
        val data = (root["data"] as? JsonArray) ?: return@cached emptyList()
        val result = mutableListOf<CoverCandidate>()
        for (element in data) {
            val item = element as? JsonObject ?: continue
            val attrs = item.obj("attributes") ?: continue
            val subtype = attrs.str("subtype")
            if (CoverMatching.formatRejected(subtype, query.isLongSeries)) continue
            val titles = mutableListOf<String>()
            attrs.str("canonicalTitle")?.let(titles::add)
            attrs.obj("titles")?.values?.forEach { value -> (value as? JsonPrimitive)?.contentOrNull()?.let(titles::add) }
            (attrs["abbreviatedTitles"] as? JsonArray)?.forEach { value ->
                (value as? JsonPrimitive)?.contentOrNull()?.let(titles::add)
            }
            val match = CoverMatching.match(titles, expectedTitles(query), threshold = query.threshold)
                ?: continue
            val poster = attrs.obj("posterImage")
            val cover = poster?.str("large") ?: poster?.str("original") ?: continue
            result += CoverCandidate(cover, "Kitsu", "kitsu", match.matchedTitle, match.score, CoverStep.DATABASE)
        }
        result.sortedByDescending { it.score }
    }

    private suspend fun lookupJikan(query: LookupQuery): List<CoverCandidate> = cached("jikan", query) {
        val url = "https://api.jikan.moe/v4/manga".toHttpUrl().newBuilder()
            .addQueryParameter("q", query.title)
            .addQueryParameter("limit", query.limit.toString())
            .build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val root = requestJson("jikan", request)
        val data = (root["data"] as? JsonArray) ?: return@cached emptyList()
        val result = mutableListOf<CoverCandidate>()
        for (element in data) {
            val item = element as? JsonObject ?: continue
            if (CoverMatching.formatRejected(item.str("type"), query.isLongSeries)) continue
            val titles = listOfNotNull(item.str("title"), item.str("title_english"), item.str("title_japanese")) +
                (item["title_synonyms"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull() }.orEmpty()
            val authors = (item["authors"] as? JsonArray)?.mapNotNull { author ->
                (author as? JsonObject)?.str("name")
            }
            val match = CoverMatching.match(
                candidateTitles = titles,
                expectedTitles = expectedTitles(query),
                candidateAuthor = authors?.takeIf { it.isNotEmpty() }?.joinToString(", "),
                expectedAuthor = query.author,
                threshold = query.threshold,
            ) ?: continue
            val images = item.obj("images")
            val jpg = images?.obj("jpg") ?: images?.obj("webp")
            val cover = jpg?.str("large_image_url") ?: jpg?.str("image_url") ?: continue
            result += CoverCandidate(cover, "MyAnimeList", "jikan", match.matchedTitle, match.score, CoverStep.DATABASE)
        }
        result.sortedByDescending { it.score }
    }

    private suspend fun requestJson(source: String, request: Request): JsonObject {
        repeat(3) { attempt ->
            queue.acquire(source)
            val response = withTimeoutOrNull(requestTimeoutMs) {
                runCatching { client.newCall(request).await() }.getOrNull()
            } ?: throw IOException("Timeout for $source")
            response.use { res ->
                if (res.code == 429) {
                    val retryAfter = res.header("Retry-After")?.toLongOrNull()?.times(1000L)
                    delay(queue.onRateLimited(retryAfter))
                    return@use
                }
                if (!res.isSuccessful) throw IOException("HTTP ${res.code} for $source")
                queue.resetBackoff()
                val text = res.body?.string() ?: throw IOException("Empty body for $source")
                return json.parseToJsonElement(text).jsonObject
            }
            if (attempt == 2) throw IOException("Rate limited by $source")
        }
        throw IOException("Rate limited by $source")
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull()
    private fun JsonPrimitive.contentOrNull(): String? = if (this is JsonPrimitive && content != "null") content.takeIf { it.isNotBlank() } else null
}
