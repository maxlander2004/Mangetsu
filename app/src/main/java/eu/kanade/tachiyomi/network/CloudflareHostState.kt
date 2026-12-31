package eu.kanade.tachiyomi.network

/**
 * App-facing view of the shared Cloudflare per-host circuit breaker.
 */
object CloudflareHostState {
    private val lastSolved = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val needsCheck = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val shownThisVisit = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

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
        needsCheck.remove(host)
        shownThisVisit.remove(host)
        CloudflareHostBreaker.resume(host)
    }

    fun clearAll() {
        lastSolved.clear()
        needsCheck.clear()
        shownThisVisit.clear()
        CloudflareHostBreaker.clear()
    }

    /** Mark a host as needing a manual check (user closed the check page unsolved). */
    fun markNeedsCheck(host: String) {
        if (host.isBlank()) return
        needsCheck[host] = true
        shownThisVisit.remove(host)
    }

    fun clearNeedsCheck(host: String) {
        needsCheck.remove(host)
    }

    fun needsCheck(host: String): Boolean = needsCheck[host] == true

    /** Returns true the first time the check page is shown for this source visit. */
    fun markShownThisVisit(host: String): Boolean {
        if (host.isBlank()) return false
        return shownThisVisit.putIfAbsent(host, true) == null
    }

    fun hasShownThisVisit(host: String): Boolean = shownThisVisit[host] == true

    fun resetVisit(host: String) {
        shownThisVisit.remove(host)
        needsCheck.remove(host)
    }

    /** Start a general search run: allow a fresh prompt per host for this run. */
    fun beginSearchRun() {
        shownThisVisit.clear()
        needsCheck.clear()
    }

    /** Start a general refresh run: allow a fresh prompt per host for this run. */
    fun beginRefreshRun() {
        shownThisVisit.clear()
        needsCheck.clear()
    }

    /** Generic run start; same effect as the named variants. */
    fun beginRun() {
        shownThisVisit.clear()
        needsCheck.clear()
    }

    fun endRun() {
        // Visit state persists until the next run; nothing to clear here.
    }
}