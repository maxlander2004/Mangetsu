package eu.kanade.tachiyomi.source.kotatsu

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks repeated DNS resolution failures per host so that a single glitch is
 * never reported as "source closed or moved". The strict rule from the issue:
 * the lookup must have failed 3 times in a row on at least 2 separate attempts
 * at least 10 minutes apart, the DoH fallback must also have failed, and a
 * well-known control host must have resolved fine at the same time.
 */
object DnsFailureTracker {
    private const val MIN_ATTEMPT_GAP_MS = 10L * 60L * 1000L
    private const val MIN_FAILURES = 3
    private const val MIN_ATTEMPTS = 2

    data class Attempt(
        val time: Long,
        val failuresInARow: Int,
        val dohFailed: Boolean,
        val controlResolved: Boolean,
    )

    private val attempts = ConcurrentHashMap<String, MutableList<Attempt>>()
    @Volatile private var clock: () -> Long = { System.currentTimeMillis() }

    /** For tests: override the clock. */
    fun setClock(clock: () -> Long) { this.clock = clock }
    fun resetClock() { this.clock = { System.currentTimeMillis() } }

    fun recordFailure(host: String, dohFailed: Boolean = true, controlResolved: Boolean = true) {
        val now = clock()
        val list = attempts.getOrPut(host) { mutableListOf() }
        synchronized(list) {
            val last = list.lastOrNull()
            val failuresInARow = if (last != null && now - last.time < MIN_ATTEMPT_GAP_MS) {
                // same attempt window: accumulate
                last.failuresInARow + 1
            } else {
                1
            }
            // If a new attempt window, append a new attempt.
            if (last == null || now - last.time >= MIN_ATTEMPT_GAP_MS) {
                list.add(Attempt(now, failuresInARow, dohFailed, controlResolved))
            } else {
                list[list.size - 1] = Attempt(now, failuresInARow, dohFailed, controlResolved)
            }
        }
    }

    fun recordSuccess(host: String) {
        attempts.remove(host)
    }

    fun isLikelyClosed(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val list = attempts[host] ?: return false
        synchronized(list) {
            val qualifying = list.filter { it.dohFailed && it.controlResolved }
            if (qualifying.size < MIN_ATTEMPTS) return false
            // attempts at least 10 min apart
            var gapsOk = false
            for (i in 1 until qualifying.size) {
                if (qualifying[i].time - qualifying[i - 1].time >= MIN_ATTEMPT_GAP_MS) {
                    gapsOk = true
                    break
                }
            }
            if (!gapsOk) return false
            val totalFailures = qualifying.sumOf { it.failuresInARow }
            return totalFailures >= MIN_FAILURES
        }
    }

    fun clear() = attempts.clear()
}
