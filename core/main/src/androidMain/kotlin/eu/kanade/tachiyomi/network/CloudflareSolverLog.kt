package eu.kanade.tachiyomi.network

import co.touchlab.kermit.Logger

/**
 * In-memory log of Cloudflare solve attempts (no cookie values).
 * CrashLogUtil adds it to the Dump logs report.
 */
object CloudflareSolverLog {
    private const val MAX_ENTRIES = 60
    private val entries = ArrayDeque<String>()

    fun record(host: String, attempt: Int, result: String, durationMs: Long) {
        val line = "Cloudflare solve host=$host attempt=$attempt result=$result ms=$durationMs"
        Logger.i { line }
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun text(): String = synchronized(entries) { entries.joinToString("\n") }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}
