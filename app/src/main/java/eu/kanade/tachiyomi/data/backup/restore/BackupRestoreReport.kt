package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Counts and reasons for the last library restore. Survives a restart in a small text file. */
object BackupRestoreReport {
    data class Entry(val title: String, val status: String, val reason: String)

    private val entries = mutableListOf<Entry>()
    private val lock = Any()

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    fun restored(title: String) = add(Entry(title, "restored", ""))
    fun skipped(title: String, reason: String) = add(Entry(title, "skipped", reason))
    fun failed(title: String, reason: String) = add(Entry(title, "failed", reason))

    private fun add(entry: Entry) {
        synchronized(lock) { entries.add(entry) }
    }

    fun counts(): Triple<Int, Int, Int> = synchronized(lock) {
        Triple(
            entries.count { it.status == "restored" },
            entries.count { it.status == "skipped" },
            entries.count { it.status == "failed" },
        )
    }

    fun allEntries(): List<Entry> = synchronized(lock) { entries.toList() }

    fun text(context: Context? = null): String = buildString {
        val (restored, skipped, failed) = counts()
        appendLine("Restored: $restored")
        appendLine("Skipped: $skipped")
        appendLine("Failed: $failed")
        val list = allEntries()
        if (list.isNotEmpty()) {
            appendLine()
            list.forEach { entry ->
                when (entry.status) {
                    "failed" -> appendLine("FAILED  ${entry.title}: ${entry.reason}")
                    "skipped" -> appendLine("SKIPPED ${entry.title}: ${entry.reason}")
                    else -> appendLine("OK      ${entry.title}")
                }
            }
        }
    }

    fun save(context: Context) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            File(context.cacheDir, "mangetsu_restore_report.txt").writeText("Restore at $stamp\n" + text(context))
        }
    }

    fun reportFile(context: Context): File = File(context.cacheDir, "mangetsu_restore_report.txt")
}
