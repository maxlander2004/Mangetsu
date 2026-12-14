package eu.kanade.tachiyomi.data.library

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory report of the last library update, used by the debug action
 * "Last library update report" in Settings > Advanced.
 */
object LibraryUpdateReport {

    data class Entry(val title: String, val result: String)

    private val entries = ConcurrentHashMap<String, String>()

    fun record(title: String, result: String) {
        entries[title] = result
    }

    fun clear() {
        entries.clear()
    }

    fun entries(): List<Entry> = entries.map { Entry(it.key, it.value) }.sortedBy { it.title }

    fun text(): String {
        if (entries.isEmpty()) return "No library update has run yet."
        return entries().joinToString("\n") { "${it.title}: ${it.result}" }
    }
}