package eu.kanade.tachiyomi.network

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Marks a batch job, such as a batch migration, that must not open the manual verification
 * window. The window would block the job and stack up once per source.
 *
 * While this is active, a source that needs a manual check is queued in
 * [CloudflareVerificationQueue] and the call fails, so the job skips that source.
 */
object CloudflareBatchMode {

    private val active = AtomicInteger(0)

    val isActive: Boolean
        get() = active.get() > 0

    fun begin() {
        active.incrementAndGet()
    }

    fun end() {
        active.updateAndGet { if (it > 1) it - 1 else 0 }
    }
}

/**
 * Marks hosts that are being checked by a background job, such as a library refresh. A check for
 * these hosts must never open a window over the current screen; it posts a notification instead.
 * The scope is per host, so the user can still browse other sources at the same time.
 */
object CloudflareBackgroundRequests {

    private val hosts = ConcurrentHashMap<String, AtomicInteger>()

    fun begin(host: String) {
        if (host.isBlank()) return
        hosts.getOrPut(host) { AtomicInteger(0) }.incrementAndGet()
    }

    fun end(host: String) {
        if (host.isBlank()) return
        hosts[host]?.let { if (it.decrementAndGet() <= 0) hosts.remove(host, it) }
    }

    fun isActive(host: String): Boolean = (hosts[host]?.get() ?: 0) > 0

    fun clearAll() {
        hosts.clear()
    }
}

/** Hosts that need a manual verification, with the URL that hit the check. */
object CloudflareVerificationQueue {

    private val entries = ConcurrentHashMap<String, String>()

    fun markRequired(host: String, url: String) {
        if (host.isBlank()) return
        entries[host] = url
    }

    fun clear(host: String) {
        entries.remove(host)
    }

    fun clearAll() {
        entries.clear()
    }

    fun entries(): List<Pair<String, String>> = entries.entries.map { it.key to it.value }

    fun hosts(): Set<String> = entries.keys.toSet()

    fun count(): Int = entries.size

    val isEmpty: Boolean
        get() = entries.isEmpty()
}
