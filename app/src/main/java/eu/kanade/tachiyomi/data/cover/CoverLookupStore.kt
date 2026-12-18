package eu.kanade.tachiyomi.data.cover

import yokai.data.DatabaseHandler

/** Stores cached lookup results (including "no match") and cover retry times. */
class CoverLookupStore(private val handler: DatabaseHandler) {

    data class Stored(val url: String?, val matchedTitle: String?, val score: Double, val fetchedAt: Long)
    data class Retry(val mangaId: Long, val attempts: Int, val nextRetryAt: Long)

    suspend fun find(titleKey: String, source: String): Stored? =
        handler.awaitOneOrNull {
            cover_lookupQueries.find(titleKey, source) { _, _, url, matchedTitle, score, fetchedAt ->
                Stored(url, matchedTitle, score, fetchedAt)
            }
        }

    suspend fun upsert(titleKey: String, source: String, result: CoverLookupResult, now: Long = System.currentTimeMillis()) {
        handler.await {
            cover_lookupQueries.upsert(
                titleKey = titleKey,
                source = source,
                url = result.url,
                matchedTitle = result.matchedTitle,
                score = result.score,
                fetchedAt = now,
            )
        }
    }

    suspend fun getRetry(mangaId: Long): Retry? =
        handler.awaitOneOrNull {
            cover_lookupQueries.getRetry(mangaId) { _, attempts, nextRetryAt ->
                Retry(mangaId, attempts.toInt(), nextRetryAt)
            }
        }

    suspend fun dueRetries(now: Long): List<Retry> =
        handler.awaitList {
            cover_lookupQueries.getDueRetries(now) { mangaId, attempts, nextRetryAt ->
                Retry(mangaId, attempts.toInt(), nextRetryAt)
            }
        }

    suspend fun setRetry(mangaId: Long, attempts: Int, nextRetryAt: Long) {
        handler.await {
            cover_lookupQueries.upsertRetry(mangaId, attempts.toLong(), nextRetryAt)
        }
    }

    suspend fun clearRetry(mangaId: Long) {
        handler.await { cover_lookupQueries.deleteRetry(mangaId) }
    }

    companion object {
        val RETRY_DELAYS_MS = listOf(
            24L * 60L * 60L * 1000L,
            3L * 24L * 60L * 60L * 1000L,
            7L * 24L * 60L * 60L * 1000L,
        )

        fun nextRetryAt(attempts: Int, now: Long): Long {
            val delay = RETRY_DELAYS_MS.getOrElse(attempts) { RETRY_DELAYS_MS.last() }
            return now + delay
        }
    }
}
