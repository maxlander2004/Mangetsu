package eu.kanade.tachiyomi.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records how the last process ended (API 30+), so "Dump crash logs" can show
 * whether the app was killed for low memory, crashed, or was stopped by the user.
 */
object ProcessExitLog {
    const val FILE_NAME = "process_exit.txt"
    private const val MAX_TRACE_CHARS = 16_000

    fun record(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (reasons.isEmpty()) return
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            val text = buildString {
                append("Saved: ${sdf.format(Date())}\n")
                reasons.forEach { info ->
                    append("time=${sdf.format(Date(info.timestamp))} reason=${reasonName(info.reason)}")
                    append(" importance=${info.importance} pssKb=${info.pss} rssKb=${info.rss}")
                    append(" description=${info.description}\n")
                    val trace = runCatching {
                        info.traceInputStream?.bufferedReader()?.use { reader ->
                            val sb = StringBuilder()
                            val buf = CharArray(8192)
                            var total = 0
                            while (total < MAX_TRACE_CHARS) {
                                val n = reader.read(buf, 0, minOf(buf.size, MAX_TRACE_CHARS - total))
                                if (n <= 0) break
                                sb.append(buf, 0, n)
                                total += n
                            }
                            sb.toString()
                        }
                    }.getOrNull()
                    if (!trace.isNullOrBlank()) {
                        append("trace:\n").append(trace.take(MAX_TRACE_CHARS)).append("\n")
                    }
                }
            }
            File(context.filesDir, FILE_NAME).writeText(text)
        }
    }

    fun read(context: Context): String {
        return runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) file.readText() else ""
        }.getOrDefault("")
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        else -> "reason_$reason"
    }
}
