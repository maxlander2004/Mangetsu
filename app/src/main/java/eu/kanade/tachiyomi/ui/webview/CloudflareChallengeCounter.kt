package eu.kanade.tachiyomi.ui.webview

/**
 * Counts real Cloudflare challenge cycles.
 *
 * A cycle is counted only when a genuinely new challenge page appears (a new Ray ID or
 * a changed `__cf_chl` URL), never on a poll of the same page. Polling the same
 * challenge a hundred times therefore counts as zero cycles.
 */
class CloudflareChallengeCounter {

    data class Key(val rayId: String?, val url: String?)

    var cycles: Int = 0
        private set

    var currentKey: Key? = null
        private set

    var pageStartedAt: Long = 0L
        private set

    var touched: Boolean = false
        private set

    /** Mark that the user touched the WebView. */
    fun markTouched() { touched = true }

    // Aliases used by call sites and tests.
    fun onNavigation(rayId: String?, url: String?, now: Long = System.currentTimeMillis()): Boolean =
        onNewChallenge(rayId, url, now)

    fun onPageStarted(rayId: String?, url: String?, now: Long = System.currentTimeMillis()): Boolean =
        onNewChallenge(rayId, url, now)

    fun onPageFinished(rayId: String?, url: String?, now: Long = System.currentTimeMillis()): Boolean =
        onNewChallenge(rayId, url, now)

    fun onChallengeStarted(rayId: String?, url: String?, now: Long = System.currentTimeMillis()): Boolean =
        onNewChallenge(rayId, url, now)

    fun onNewChallenge(rayId: String?, url: String?, now: Long = System.currentTimeMillis()): Boolean {
        val key = Key(rayId?.takeIf { it.isNotBlank() }, url?.takeIf { it.isNotBlank() })
        if (key == currentKey) return false
        currentKey = key
        cycles++
        pageStartedAt = now
        touched = false
        return true
    }

    fun poll() {}
    fun tick() {}
    fun checkState() {}

    /** Reset for a page reload/restart. */
    fun reset() {
        cycles = 0
        currentKey = null
        pageStartedAt = 0L
        touched = false
    }

    /** Seconds the current challenge page has been on screen. */
    fun secondsOnPage(now: Long = System.currentTimeMillis()): Long =
        if (pageStartedAt == 0L) 0L else (now - pageStartedAt) / 1000L
}