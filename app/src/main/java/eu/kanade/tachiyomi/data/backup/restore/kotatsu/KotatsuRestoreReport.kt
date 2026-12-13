package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import android.content.Context
import co.touchlab.kermit.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * A small, persistent report of how Kotatsu read progress was restored. It is
 * written to a text file so it survives a restart and can be shared.
 */
object KotatsuRestoreReport {

    data class Entry(
        val mangaId: Long,
        val title: String?,
        val status: String, // resolved / pending / failed
        val strategy: String? = null,
        val approximate: Boolean = false,
        val backupChapterId: Long = 0L,
        val liveChapterIds: List<Long> = emptyList(),
        val reason: String? = null,
    )

    private val entries = mutableListOf<Entry>()
    private val lock = Any()

    private fun reportFile(context: Context): File =
        File(context.cacheDir, "kotatsu_restore_report.txt")

    fun record(entry: Entry) {
        synchronized(lock) {
            entries.add(entry)
        }
        Logger.d { "KotatsuRestoreReport: ${entry.status} manga=${entry.mangaId} strategy=${entry.strategy} approx=${entry.approximate} backupId=${entry.backupChapterId} liveIds=${entry.liveChapterIds} reason=${entry.reason}" }
        runCatching {
            val ctx = Injekt.get<android.app.Application>()
            appendToFile(ctx, entry)
        }
    }

    fun recordResolved(
        mangaId: Long,
        title: String?,
        strategy: String,
        approximate: Boolean,
        backupChapterId: Long,
        liveChapterIds: List<Long>,
    ) = record(
        Entry(
            mangaId = mangaId,
            title = title,
            status = "resolved",
            strategy = strategy,
            approximate = approximate,
            backupChapterId = backupChapterId,
            liveChapterIds = liveChapterIds,
        ),
    )

    fun recordPending(mangaId: Long, title: String?, reason: String?) =
        record(Entry(mangaId = mangaId, title = title, status = "pending", reason = reason))

    fun recordFailed(mangaId: Long, title: String?, reason: String?) =
        record(Entry(mangaId = mangaId, title = title, status = "failed", reason = reason))

    fun totals(): String {
        synchronized(lock) {
            val byStrategy = entries.filter { it.status == "resolved" }.groupingBy { it.strategy ?: "?" }.eachCount()
            val pending = entries.count { it.status == "pending" }
            val failed = entries.count { it.status == "failed" }
            val approx = entries.count { it.approximate }
            return buildString {
                append("resolved: ")
                append(byStrategy.entries.joinToString(", ") { "${it.value} by ${it.key}" })
                if (approx > 0) append(" ($approx approximate)")
                append("; pending: $pending; failed: $failed")
            }
        }
    }

    fun allEntries(): List<Entry> = synchronized(lock) { entries.toList() }

    private fun appendToFile(context: Context, entry: Entry) {
        val file = reportFile(context)
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
        file.appendText("[${sdf.format(Date())}] manga=${entry.mangaId} title=${entry.title} status=${entry.status} strategy=${entry.strategy} approx=${entry.approximate} backupId=${entry.backupChapterId} liveIds=${entry.liveChapterIds} reason=${entry.reason}\n")
    }

    fun reportFile(): File? = runCatching { reportFile(Injekt.get<android.app.Application>()) }.getOrNull()

    fun clear() {
        synchronized(lock) { entries.clear() }
        runCatching { reportFile(Injekt.get<android.app.Application>()).delete() }
    }
}