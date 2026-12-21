package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import eu.kanade.tachiyomi.network.UserAgentPool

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

/** Applies a browser-like UA plus matching client-hint metadata to a WebView when supported. */
fun applyBrowserLikeWebViewSettings(context: Context, webView: WebView, browserLike: Boolean) {
    val engineUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
    val ua = if (browserLike) browserLikeUserAgent(engineUa) else engineUa
    if (!ua.isNullOrBlank()) webView.settings.userAgentString = ua
    if (!browserLike) return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
    val major = UserAgentPool.webViewMajorVersion(context)
            val brands = listOf(
        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Chromium").setMajorVersion(major.toString()).setFullVersion("$major.0.0.0").build(),
        androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Google Chrome").setMajorVersion(major.toString()).setFullVersion("$major.0.0.0").build(),
    )
    val metadata = androidx.webkit.UserAgentMetadata.Builder()
        .setBrandVersionList(brands)
        .setFullVersion("$major.0.0.0")
        .setPlatform("Android")
        .setMobile(true)
        .build()
    runCatching { WebSettingsCompat.setUserAgentMetadata(webView.settings, metadata) }
}

/** Builds Sec-CH-UA* headers that match the given User-Agent string. */
fun clientHintsForUserAgent(context: Context, userAgent: String?): Map<String, String> {
    val ua = userAgent ?: return emptyMap()
    if (!ua.contains("Chrome") && !ua.contains("Chromium")) return emptyMap()
    val major = Regex("Chrome/(\\d+)").find(ua)?.groupValues?.get(1)?.toIntOrNull()
        ?: UserAgentPool.webViewMajorVersion(context)
    val mobile = if (ua.contains("Mobile")) "?1" else "?0"
    val platform = when {
        ua.contains("Windows") -> "Windows"
        ua.contains("Macintosh") -> "macOS"
        ua.contains("Linux") && !ua.contains("Android") -> "Linux"
        else -> "Android"
    }
    return mapOf(
        "Sec-CH-UA" to "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\"",
        "Sec-CH-UA-Mobile" to mobile,
        "Sec-CH-UA-Platform" to "\"$platform\"",
    )
}
