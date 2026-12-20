package eu.kanade.tachiyomi.network.interceptor

import eu.kanade.tachiyomi.network.HostUserAgentStore
import eu.kanade.tachiyomi.network.UserAgentEntry
import eu.kanade.tachiyomi.network.UserAgentPreset
import okhttp3.Interceptor
import okhttp3.Response

class UserAgentInterceptor(
    private val defaultUserAgentProvider: () -> String,
    private val hostUserAgentStore: HostUserAgentStore? = null,
    private val contextProvider: (() -> android.content.Context)? = null,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val host = originalRequest.url.host
        val requestUa = originalRequest.header("User-Agent")

        // If a per-host store is wired, prefer it.
        val store = hostUserAgentStore
        val entry: UserAgentEntry? = if (store != null && contextProvider != null) {
            val ctx = contextProvider()
            store.currentEntry(ctx, host, requestUa)
        } else null

        // Respect a parser-set UA only while the host is on PARSER_DEFAULT.
        val preset = entry?.preset
        if (preset == UserAgentPreset.PARSER_DEFAULT && !requestUa.isNullOrBlank()) {
            return chain.proceed(originalRequest)
        }

        val uaToApply = entry?.userAgent?.takeIf { it.isNotBlank() }
            ?: if (requestUa.isNullOrBlank()) defaultUserAgentProvider() else null

        if (uaToApply == null) {
            return chain.proceed(originalRequest)
        }

        val builder = originalRequest.newBuilder()
            .removeHeader("User-Agent")
            .addHeader("User-Agent", uaToApply)
        // Apply matching client hints for Chrome presets; remove them for others.
        val hints = entry?.clientHints ?: emptyMap()
        listOf("Sec-CH-UA", "Sec-CH-UA-Mobile", "Sec-CH-UA-Platform").forEach { h ->
            builder.removeHeader(h)
        }
        hints.forEach { (k, v) -> builder.addHeader(k, v) }
        return chain.proceed(builder.build())
    }
}