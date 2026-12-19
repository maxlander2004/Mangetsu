package eu.kanade.tachiyomi.network

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shared state for automatic Cloudflare verification.
 *
 * The interceptor on a network thread asks the UI solver to resolve a challenge, then waits for
 * the result. The solver activity records the browser User-Agent it used, because Cloudflare
 * binds cf_clearance cookies to the User-Agent that solved the challenge.
 */
object CloudflareVerification {

    class Waiter internal constructor() {
        internal val latch = CountDownLatch(1)

        @Volatile
        internal var result: Boolean? = null
    }

    private val pending = ConcurrentHashMap<String, Waiter>()
    private val solvedAt = ConcurrentHashMap<String, Long>()
    private val solvedUserAgents = ConcurrentHashMap<String, String>()

    fun begin(host: String): Waiter {
        val waiter = Waiter()
        pending[host] = waiter
        return waiter
    }

    fun await(host: String, waiter: Waiter, timeoutMs: Long): Boolean {
        val finished = runCatching { waiter.latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        pending.remove(host, waiter)
        return finished && waiter.result == true
    }

    /** Waits like [await], but stops early when [isCanceled] becomes true. */
    fun await(host: String, waiter: Waiter, timeoutMs: Long, isCanceled: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var finished = false
        try {
            while (true) {
                if (isCanceled()) {
                    waiter.result = false
                    return false
                }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return false
                if (waiter.latch.await(minOf(remaining, 100L), TimeUnit.MILLISECONDS)) {
                    finished = true
                    break
                }
            }
            return finished && waiter.result == true
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            waiter.result = false
            return false
        } finally {
            pending.remove(host, waiter)
        }
    }

    fun cancel(host: String, waiter: Waiter) {
        pending.remove(host, waiter)
        waiter.result = false
        waiter.latch.countDown()
    }

    fun complete(host: String, success: Boolean) {
        val waiter = pending.remove(host) ?: return
        if (success) solvedAt[host] = System.currentTimeMillis()
        waiter.result = success
        waiter.latch.countDown()
    }

    /** Remember a successful solve and the User-Agent that Cloudflare saw in the WebView. */
    fun recordSolved(host: String, userAgent: String?) {
        solvedAt[host] = System.currentTimeMillis()
        if (!userAgent.isNullOrBlank()) {
            solvedUserAgents[host] = userAgent
        }
    }

    fun lastSolvedAt(host: String): Long? = solvedAt[host]

    fun userAgentFor(host: String): String? = solvedUserAgents[host]

    fun clear(host: String) {
        solvedAt.remove(host)
        solvedUserAgents.remove(host)
    }
}

/** Tracks whether the app has a visible activity, so background jobs do not open UI. */
object AppVisibility {
    @Volatile
    var isForeground: Boolean = false
}
