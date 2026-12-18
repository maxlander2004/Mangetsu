package eu.kanade.tachiyomi.data.cover

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-memory cache of lookup results, including "no match", kept for 30 days. */
class CoverLookupCache(
    private val ttlMs: Long = TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val result: CoverLookupResult, val fetchedAt: Long)

    private val entries = mutableMapOf<String, Entry>()

    @Synchronized
    fun get(titleKey: String, source: String): CoverLookupResult? {
        val key = key(titleKey, source)
        val entry = entries[key] ?: return null
        if (clock() - entry.fetchedAt > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.result
    }

    @Synchronized
    fun put(titleKey: String, source: String, result: CoverLookupResult) {
        entries[key(titleKey, source)] = Entry(result, clock())
    }

    @Synchronized
    fun isNoMatch(titleKey: String, source: String): Boolean =
        get(titleKey, source)?.let { it.url == null } == true

    @Synchronized
    fun clear() = entries.clear()

    private fun key(titleKey: String, source: String) = "$source|$titleKey"

    companion object {
        const val TTL_MS = 30L * 24L * 60L * 60L * 1000L
    }
}

/** Serialises public database requests and backs off after HTTP 429. */
class CoverRequestQueue(
    private val minIntervalMs: (String) -> Long = { source ->
        when (source) {
            "jikan" -> 334L
            "anilist" -> 667L
            else -> 250L
        }
    },
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    private val mutex = Mutex()
    private var lastRequestAt = 0L
    private var backoffUntil = 0L
    private var backoffMs = 0L

    suspend fun acquire(source: String) {
        mutex.withLock {
            val waitUntil = maxOf(lastRequestAt + minIntervalMs(source), backoffUntil)
            val wait = waitUntil - now()
            if (wait > 0) sleep(wait)
            lastRequestAt = now()
        }
    }

    /** Returns the delay to wait before the next request after a rate-limit answer. */
    fun onRateLimited(retryAfterMs: Long? = null): Long {
        backoffMs = if (backoffMs == 0L) {
            retryAfterMs?.coerceAtLeast(1_000L) ?: 1_000L
        } else {
            maxOf(backoffMs * 2, retryAfterMs ?: 0L).coerceAtMost(60_000L)
        }
        backoffUntil = now() + backoffMs
        return backoffMs
    }

    fun resetBackoff() {
        backoffMs = 0L
        backoffUntil = 0L
    }
}
