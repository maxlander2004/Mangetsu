package eu.kanade.tachiyomi.network

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-host circuit breaker for Cloudflare solves. Pure logic with an injectable clock.
 *
 * After [failureThreshold] consecutive failed solves for a host, the host is paused for
 * [pauseMs]. While paused, requests fail immediately instead of waiting for the solver.
 */
open class CloudflareHostCircuitBreaker(
    private val failureThreshold: Int = 2,
    private val pauseMs: Long = 10L * 60L * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val consecutiveFailures = ConcurrentHashMap<String, Int>()
    private val pausedUntil = ConcurrentHashMap<String, Long>()

    fun isPaused(host: String): Boolean {
        val until = pausedUntil[host] ?: return false
        if (clock() >= until) {
            pausedUntil.remove(host, until)
            return false
        }
        return true
    }

    /** Records a failed solve. Returns true when the host is paused. */
    fun recordFailure(host: String): Boolean {
        val count = consecutiveFailures.merge(host, 1) { old, _ -> old + 1 } ?: 1
        if (count >= failureThreshold) {
            if (!isPaused(host)) {
                pausedUntil[host] = clock() + pauseMs
            }
            return true
        }
        return isPaused(host)
    }

    fun pause(host: String) {
        pausedUntil[host] = clock() + pauseMs
    }

    fun recordSuccess(host: String) {
        consecutiveFailures.remove(host)
        pausedUntil.remove(host)
    }

    fun resume(host: String) {
        consecutiveFailures.remove(host)
        pausedUntil.remove(host)
    }

    fun pausedHosts(): Map<String, Long> = pausedUntil.filter { (_, until) -> clock() < until }

    fun clear() {
        consecutiveFailures.clear()
        pausedUntil.clear()
    }

    companion object {
        const val PAUSED_MESSAGE = "Needs a captcha check. Open the source and tap verify."
    }
}

/** Shared breaker used by the network interceptor and the app. */
object CloudflareHostBreaker : CloudflareHostCircuitBreaker()
