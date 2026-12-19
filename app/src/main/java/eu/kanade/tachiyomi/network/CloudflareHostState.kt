package eu.kanade.tachiyomi.network

/**
 * App-facing view of the shared Cloudflare per-host circuit breaker.
 */
object CloudflareHostState {
    private val lastSolved = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun pause(host: String) = CloudflareHostBreaker.pause(host)

    fun resume(host: String) = CloudflareHostBreaker.resume(host)

    fun isPaused(host: String): Boolean = CloudflareHostBreaker.isPaused(host)

    fun markSolved(host: String) {
        lastSolved[host] = System.currentTimeMillis()
        CloudflareHostBreaker.recordSuccess(host)
    }

    fun lastSolvedAt(host: String): Long? = lastSolved[host]

    fun pausedHosts(): Map<String, Long> = CloudflareHostBreaker.pausedHosts()

    fun clear(host: String) {
        lastSolved.remove(host)
        CloudflareHostBreaker.resume(host)
    }

    fun clearAll() {
        lastSolved.clear()
        CloudflareHostBreaker.clear()
    }
}
