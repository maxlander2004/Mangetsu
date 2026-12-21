package eu.kanade.tachiyomi.util

import android.content.Context
import co.touchlab.kermit.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Breadcrumb log for restore, kept in filesDir so it survives a process kill.
 * It is included in "Dump crash logs".
 */
object RestoreTrace {
    const val FILE_NAME = "restore_trace.txt"
    private const val MAX_BYTES = 512 * 1024

    @Synchronized
    fun log(context: Context, message: String) {
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists() && file.length() > MAX_BYTES) {
                file.delete()
            }
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
            val maxMb = rt.maxMemory() / (1024 * 1024)
            val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            file.appendText("[$time] mem=${usedMb}/${maxMb}MB $message\n")
        }.onFailure { Logger.e(it) { "RestoreTrace write failed" } }
    }

    fun read(context: Context): String {
        return runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) file.readText().takeLast(MAX_BYTES) else ""
        }.getOrDefault("")
    }
}
