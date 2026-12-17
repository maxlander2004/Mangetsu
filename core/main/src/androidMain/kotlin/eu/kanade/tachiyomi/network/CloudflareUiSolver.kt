package eu.kanade.tachiyomi.network

/**
 * Lets the core network layer ask the app to show the Cloudflare verification WebView.
 * The app implements this so ordinary background downloads can fail without opening UI.
 */
interface CloudflareUiSolver {
    fun canShowUi(): Boolean

    /**
     * Show the verification UI for [url] and return true only when clearance was obtained.
     */
    fun resolve(url: String, host: String, timeoutMs: Long): Boolean
}
