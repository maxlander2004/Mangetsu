package eu.kanade.tachiyomi.network

/**
 * Cloudflare Turnstile often never finishes for a WebView User-Agent that carries the
 * WebView markers `; wv` and `Version/4.0 `. This helper turns the WebView User-Agent into
 * a browser-like one: the markers are removed and nothing else changes, so the real Chrome
 * version and the device model stay.
 */
fun browserLikeUserAgent(webViewUserAgent: String?): String? {
    val clean = sanitizeCloudflareUserAgent(webViewUserAgent) ?: return null
    var out = clean
    if (out.contains("; wv")) out = out.replace("; wv", "")
    if (out.contains("Version/4.0 ")) out = out.replace("Version/4.0 ", "")
    return sanitizeCloudflareUserAgent(out)
}

/** True when the User-Agent has no WebView markers left. */
fun isBrowserLikeUserAgent(userAgent: String?): Boolean {
    val ua = userAgent ?: return false
    return !ua.contains("; wv") && !ua.contains("Version/4.0 ")
}

/** Desktop User-Agent used by the "Try desktop mode" button of the manual dialog. */
const val CLOUDFLARE_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Safari/537.36"
