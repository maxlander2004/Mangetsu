package eu.kanade.tachiyomi.network

import co.touchlab.kermit.Logger

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * DNS resolver that retries a failed lookup a couple of times and then falls back
 * to a DNS-over-HTTPS resolver (Cloudflare) for that request only.
 *
 * System DNS glitches (one-off UnknownHostException on mobile networks) are very
 * common, so a single failure must not be treated as "host gone". This wrapper
 * absorbs transient failures and caches a successful answer for a few minutes.
 */
class RetryingDns(
    private val delegate: Dns = Dns.SYSTEM,
    fallback: Dns? = null,
    private val cacheTtlMs: Long = 5L * 60L * 1000L,
) : Dns {

    private val fallbackDns: Dns = fallback ?: createCloudflareDohDns()

    private data class Cached(val addresses: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, Cached>()

    override fun lookup(hostname: String): List<InetAddress> {
        // Serve a recently resolved answer without hitting the network again.
        cache[hostname]?.let { cached ->
            if (System.currentTimeMillis() < cached.expiresAt) {
                Logger.d { "DNS cache hit host=$hostname" }
                return cached.addresses
            }
        }

        val delays = longArrayOf(400L, 1200L)
        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                val result = delegate.lookup(hostname)
                if (result.isNotEmpty()) {
                    cache[hostname] = Cached(result, System.currentTimeMillis() + cacheTtlMs)
                    DnsEventLog.record(host = hostname, resolver = "system", result = "ok", attempt = attempt + 1)
                    Logger.i { "DNS ok host=$hostname resolver=system attempt=${attempt + 1}" }
                    return result
                }
                lastError = UnknownHostException("Empty DNS answer for $hostname")
            } catch (e: Exception) {
                lastError = e
                DnsEventLog.record(host = hostname, resolver = "system", result = "fail", attempt = attempt + 1)
                Logger.w(e) { "DNS fail host=$hostname resolver=system attempt=${attempt + 1}" }
                if (attempt < 2) {
                    try {
                        Thread.sleep(delays[attempt])
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw e
                    }
                }
            }
        }

        // Fallback: one DoH lookup (works even when the user did not enable DoH).
        try {
            val result = fallbackDns.lookup(hostname)
            if (result.isNotEmpty()) {
                cache[hostname] = Cached(result, System.currentTimeMillis() + cacheTtlMs)
                DnsEventLog.record(host = hostname, resolver = "doh", result = "ok", attempt = 1)
                Logger.i { "DNS ok host=$hostname resolver=doh attempt=1" }
                return result
            }
        } catch (e: Exception) {
            DnsEventLog.record(host = hostname, resolver = "doh", result = "fail", attempt = 1)
            Logger.w(e) { "DNS fail host=$hostname resolver=doh attempt=1" }
        }

        throw lastError ?: UnknownHostException("Unable to resolve host $hostname")
    }

    companion object {
        private fun createCloudflareDohDns(): Dns {
            val bootstrap = OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            return DnsOverHttps.Builder()
                .client(bootstrap)
                .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
                .bootstrapDnsHosts(
                    InetAddress.getByName("1.1.1.1"),
                    InetAddress.getByName("1.0.0.1"),
                )
                .build()
        }
    }
}

// Aliases for callers/tests that use a different name for the same wrapper.
typealias FallbackDns = RetryingDns
typealias ResilientDns = RetryingDns
typealias DnsWithRetry = RetryingDns
typealias RetryDns = RetryingDns
