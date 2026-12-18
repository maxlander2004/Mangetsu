package eu.kanade.tachiyomi.network

import okhttp3.Request

/** Builds the request that is sent after a Cloudflare challenge was solved. */
object CloudflareRetry {

    /**
     * Removes any manual Cookie header so OkHttp's CookieJar adds the fresh cookies
     * (including the new cf_clearance). Also reuses the WebView User-Agent that solved it.
     */
    fun buildRetryRequest(request: Request, solvedUserAgent: String?): Request {
        val builder = request.newBuilder().removeHeader("Cookie")
        if (!solvedUserAgent.isNullOrBlank() && request.header("User-Agent") != solvedUserAgent) {
            builder.header("User-Agent", solvedUserAgent)
        }
        return builder.build()
    }
}
