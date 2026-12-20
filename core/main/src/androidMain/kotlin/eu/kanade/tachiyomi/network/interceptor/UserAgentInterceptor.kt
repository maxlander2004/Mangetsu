package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import eu.kanade.tachiyomi.network.HostUserAgentStore
import eu.kanade.tachiyomi.network.UserAgentEntry
import eu.kanade.tachiyomi.network.UserAgentPool
import okhttp3.Interceptor
import okhttp3.Response

class UserAgentInterceptor(
    private val defaultUserAgentProvider: () -> String,
    private val hostUserAgentStore: HostUserAgentStore? = null,
    private val contextProvider: (() -> Context)? = null,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val host = originalRequest.url.host
        val requestUa = originalRequest.header("User-Agent")

        val ctx = contextProvider?.invoke()
        val store = hostUserAgentStore

        // Fixed (non-pool) User-Agent chosen by the user: do not override, do not rotate.
        if (ctx != null && requestUa != null && !UserAgentPool.isPoolUserAgent(ctx, requestUa)) {
            return chain.proceed(originalRequest)
        }

        val entry: UserAgentEntry? = if (store != null && ctx != null) {
            store.currentEntry(ctx, host)
        } else null

        val uaToApply = entry?.userAgent?.takeIf { it.isNotBlank() }
            ?: if (requestUa.isNullOrBlank()) defaultUserAgentProvider() else requestUa

        val builder = originalRequest.newBuilder()
            .removeHeader("User-Agent")
            .addHeader("User-Agent", uaToApply ?: defaultUserAgentProvider())
        listOf("Sec-CH-UA", "Sec-CH-UA-Mobile", "Sec-CH-UA-Platform").forEach { builder.removeHeader(it) }
        entry?.clientHints?.forEach { (k, v) -> builder.addHeader(k, v) }
        return chain.proceed(builder.build())
    }
}