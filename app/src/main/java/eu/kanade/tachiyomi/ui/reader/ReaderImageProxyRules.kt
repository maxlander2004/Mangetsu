package eu.kanade.tachiyomi.ui.reader

import java.net.URLEncoder

/**
 * Small rules for requesting reader page images through an image proxy.
 */
object ReaderImageProxyRules {

    /**
     * Builds the wsrv.nl proxy URL for [originalUrl].
     */
    fun proxyUrl(originalUrl: String): String =
        "https://wsrv.nl/?url=${URLEncoder.encode(originalUrl, "UTF-8")}&we"

    /**
     * True when the source has no custom headers that the proxy cannot forward.
     */
    fun shouldUseProxy(hasCustomHeaders: Boolean): Boolean = !hasCustomHeaders

    /**
     * True when [url] is a plain HTTP(S) image URL.
     */
    fun isPlainImageUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}

val ImageProxyRules = ReaderImageProxyRules
val WsrvProxyRules = ReaderImageProxyRules