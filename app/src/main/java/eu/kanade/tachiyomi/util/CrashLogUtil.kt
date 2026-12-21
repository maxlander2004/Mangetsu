package eu.kanade.tachiyomi.util

import android.content.Context
import android.net.Uri
import android.os.Build
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withNonCancellableContext
import eu.kanade.tachiyomi.util.system.withUIContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.storage.StorageManager
import yokai.i18n.MR
import yokai.util.lang.getString
import java.io.IOException

class CrashLogUtil(private val context: Context) {

    private val notificationBuilder = context.notificationBuilder(Notifications.CHANNEL_CRASH_LOGS) {
        setSmallIcon(R.drawable.ic_mangetsu_notification)
    }

    /**
     * Writes the device info, the stack trace and the current logcat to a file in the
     * cache folder. Returns the file [Uri], or null when the file could not be written.
     */
    suspend fun dumpLogs(exception: Throwable? = null): Uri? = withNonCancellableContext {
        try {
            val file = context.createFileInCacheDir(CRASH_LOG_FILE_NAME)
            val logcat = readLogcat()
            val coverReport = readCoverReport()

            file.writeText(
                buildString {
                    append(getDebugInfo())
                    append("\n\n")
                    exception?.let {
                        append(it.stackTraceToString())
                        append("\n\n")
                    }
                    append("----- Cloudflare solver -----\n")
                    append(eu.kanade.tachiyomi.network.CloudflareSolverLog.text())
                    append("\n\n----- DNS events -----\n")
                    append(eu.kanade.tachiyomi.network.DnsEventLog.text())
                    append("\n\n----- Cover loads -----\n")
                    append(eu.kanade.tachiyomi.network.CoverLoadLog.summary())
                    append("\n")
                    append(eu.kanade.tachiyomi.network.CoverLoadLog.text())
                    append("\n\n----- Process exit reasons -----\n")
                    append(ProcessExitLog.read(context))
                    append("\n\n----- Kermit log (last 200 lines) -----\n")
                    append(readKermitLog())
                    append("\n\n----- Last crash (file fallback) -----\n")
                    append(readLastCrash())
                    append("\n\n----- Cover report -----\n")
                    append(coverReport)
                    append("\n\n----- Restore trace -----\n")
                    append(RestoreTrace.read(context))
                    append("\n\n----- logcat -----\n")
                    append(logcat)
                },
            )

            val uri = file.getUriCompat(context)
            showNotification(uri)
            uri
        } catch (e: IOException) {
            withUIContext { context.toast(context.getString(MR.strings.crash_log_failed)) }
            null
        }
    }

    /**
     * Runs logcat and returns its output. It never blocks longer than [LOGCAT_TIMEOUT_MS],
     * so the file is written only after logcat finished (or timed out).
     */
    private fun readLogcat(): String {
        val process = try {
            ProcessBuilder("logcat", "-d", "*:E").redirectErrorStream(true).start()
        } catch (e: Exception) {
            return "logcat could not start: ${e.message}\n"
        }

        val output = StringBuilder()
        try {
            val reader = process.inputStream.bufferedReader()
            val deadline = System.currentTimeMillis() + LOGCAT_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                while (reader.ready()) {
                    output.append(reader.readLine() ?: break).append('\n')
                }
                if (!process.isAlive) break
                Thread.sleep(LOGCAT_POLL_MS)
            }
        } catch (e: IOException) {
            output.append("Reading logcat failed: ${e.message}\n")
        } finally {
            process.destroy()
        }
        return output.toString()
    }

    fun getDebugInfo(): String {
        return """
            App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}, ${BuildConfig.COMMIT_SHA}, ${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TIME})
            Android version: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})
            Android build ID: ${Build.DISPLAY}
            Device brand: ${Build.BRAND}
            Device manufacturer: ${Build.MANUFACTURER}
            Device name: ${Build.DEVICE}
            Device model: ${Build.MODEL}
            Device product name: ${Build.PRODUCT}
        """.trimIndent()
    }

    private fun readLastCrash(): String {
        return runCatching {
            val f = java.io.File(context.filesDir, eu.kanade.tachiyomi.ui.crash.GlobalExceptionHandler.LAST_CRASH_FILE)
            if (f.exists()) f.readText() else "no last crash file\n"
        }.getOrDefault("could not read last crash file\n")
    }

    private suspend fun readCoverReport(): String {
        return runCatching {
            val getLibrary = runCatching { Injekt.get<yokai.domain.manga.interactor.GetLibraryManga>() }.getOrNull()
            val store = eu.kanade.tachiyomi.data.cover.CoverTitleStateStore(context)
            val coverFinder = runCatching { Injekt.get<eu.kanade.tachiyomi.data.cover.CoverFinder>() }.getOrNull()
            val list = getLibrary?.await().orEmpty()
            val sb = StringBuilder()
            sb.append("total library: ${list.size}\n")
            val missing = list.filter { lm ->
                val m = lm.manga
                if (m.source == eu.kanade.tachiyomi.source.LocalSource.ID) return@filter false
                if (coverFinder != null) !coverFinder.hasValidCover(m) else {
                    val url = m.thumbnail_url
                    url.isNullOrBlank() || runCatching { eu.kanade.tachiyomi.data.cache.CoverCache(context).getCoverFile(url, false)?.exists() != true }.getOrDefault(true)
                }
            }
            sb.append("missing covers: ${missing.size}\n")
            // count by reason (lastError)
            val byReason = missing.groupingBy { store.get(it.manga.id ?: -1).lastError.ifBlank { "unknown" } }.eachCount()
            sb.append("by reason: $byReason\n")
            sb.append("by step: ${missing.groupingBy { store.get(it.manga.id ?: -1).lastStep.ifBlank { "unknown" } }.eachCount()}\n")
            sb.append("by state: done=${missing.count { store.get(it.manga.id ?: -1).restoreFillDone }} gaveup/backoff=${missing.count { store.get(it.manga.id ?: -1).missAttempts >= 5 }} nevertried=${missing.count { store.get(it.manga.id ?: -1).checkedAt == 0L }}\n")
            for (lm in missing.take(200)) {
                val m = lm.manga
                val id = m.id ?: -1
                val st = store.get(id)
                sb.append("id=$id source=${m.source} state=done:${st.restoreFillDone} miss:${st.missAttempts} checked:${st.checkedAt} err:${st.lastError} step:${st.lastStep}\n")
            }
            if (missing.size > 200) sb.append("... ${missing.size - 200} more\n")
            sb.toString()
        }.getOrDefault("could not build cover report\n")
    }

    private fun readKermitLog(): String {
        return runCatching {
            val logsDir = runCatching { Injekt.get<StorageManager>().getLogsDirectory() }.getOrNull()
            val logFile = logsDir?.listFiles()?.filter { it.name?.endsWith(".log") == true }?.maxByOrNull { it.lastModified() }
            logFile?.openInputStream()?.bufferedReader()?.use { reader ->
                reader.readLines().takeLast(200).joinToString("\n")
            } ?: "no kermit log available\n"
        }.getOrDefault("could not read kermit log\n")
    }

    private fun showNotification(uri: Uri) {
        context.notificationManager.cancel(Notifications.ID_CRASH_LOGS)
        with(notificationBuilder) {
            setContentTitle(context.getString(MR.strings.crash_log_saved))

            // Clear old actions if they exist
            clearActions()

            addAction(
                R.drawable.ic_bug_report_24dp,
                context.getString(MR.strings.open_log),
                NotificationReceiver.openErrorOrSkippedLogPendingActivity(context, uri),
            )

            addAction(
                R.drawable.ic_share_24dp,
                context.getString(MR.strings.share),
                NotificationReceiver.shareCrashLogPendingBroadcast(context, uri, Notifications.ID_CRASH_LOGS),
            )

            context.notificationManager.notify(Notifications.ID_CRASH_LOGS, build())
        }
    }

    companion object {
        const val CRASH_LOG_FILE_NAME = "mangetsu_crash_logs.txt"
        private const val LOGCAT_TIMEOUT_MS = 5_000L
        private const val LOGCAT_POLL_MS = 50L
    }
}
