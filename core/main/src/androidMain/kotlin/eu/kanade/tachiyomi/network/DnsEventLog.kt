package eu.kanade.tachiyomi.network

import co.touchlab.kermit.Logger

/** In-memory log of the last 30 DNS events, included in Dump crash logs. */
object DnsEventLog {
    private const val MAX_ENTRIES = 30
    private val entries = ArrayDeque<String>()

    fun record(host: String, resolver: String, result: String, attempt: Int = 1) {
        val line = "DNS host=$host resolver=$resolver result=$result attempt=$attempt"
        Logger.i { line }
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun text(): String = synchronized(entries) { entries.joinToString("\n") }

    fun clear() = synchronized(entries) { entries.clear() }
}
