package eu.kanade.tachiyomi.network

/**
 * Lets the core network layer ask the app to show the Cloudflare verification WebView.
 * The app implements this so ordinary background downloads can fail without opening UI.
 */
interface CloudflareUiSolver {
    fun canShowUi(): Boolean

    /**
     * Show the verification UI for [url] and return the typed result.
     * When [manualOnly] is true the dialog opens straight in manual mode.
     * [isCanceled] lets the caller stop waiting when the HTTP call is canceled.
     */
    fun resolve(
        url: String,
        host: String,
        timeoutMs: Long,
        manualOnly: Boolean = false,
        isCanceled: () -> Boolean = { false },
    ): CloudflareSolveResult

    /**
     * Posts one notification for [host] (the app throttles it) that opens the verify dialog.
     */
    fun showVerifyNotification(url: String, host: String) {}
}
