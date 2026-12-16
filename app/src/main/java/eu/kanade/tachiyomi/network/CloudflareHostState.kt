package eu.kanade.tachiyomi.network

import java.util.concurrent.ConcurrentHashMap

object CloudflareHostState {
    private val pausedHosts = ConcurrentHashMap<String, Long>()
    private val lastSolved = ConcurrentHashMap<String, Long>()

    fun pause(host: String) {
        pausedHosts[host] = System.currentTimeMillis()
    }

    fun resume(host: String) {
        pausedHosts.remove(host)
    }

    fun isPaused(host: String): Boolean = pausedHosts.containsKey(host)

    fun markSolved(host: String) {
        lastSolved[host] = System.currentTimeMillis()
        pausedHosts.remove(host)
    }

    fun lastSolvedAt(host: String): Long? = lastSolved[host]

    fun pausedHosts(): Map<String, Long> = pausedHosts.toMap()

    fun solvedHosts(): Map<String, Long> = lastSolved.toMap()

    fun clear(host: String) {
        pausedHosts.remove(host)
        lastSolved.remove(host)
    }

    fun clearAll() {
        pausedHosts.clear()
        lastSolved.clear()
    }
}