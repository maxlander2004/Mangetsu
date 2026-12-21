package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.backup.BackupConst
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.RestoreTrace
import eu.kanade.tachiyomi.util.system.jobIsRunning
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.workManager
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import yokai.i18n.MR
import yokai.util.lang.getString

class BackupRestoreJob(val context: Context, workerParams: WorkerParameters) : CoroutineWorker(context, workerParams) {

    private val notifier = BackupNotifier(context.localeContext)
    private val restorer = BackupRestorer(context, notifier)

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showRestoreProgress(progress = -1).build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )
    }

    override suspend fun doWork(): Result {
        val localFile = inputData.getString(EXTRA_LOCAL_PATH)
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0 }
        val uriPath = inputData.getString(BackupConst.EXTRA_URI)
        val uri = uriPath?.let { runCatching { Uri.parse(it) }.getOrNull() }

        RestoreTrace.log(context, "restore job start local=${localFile?.name} uri=$uriPath")
        tryToSetForeground()

        return withIOContext {
            try {
                if (localFile == null && uri == null) {
                    RestoreTrace.log(context, "restore job has no readable input")
                    notifier.showRestoreError(context.getString(MR.strings.restore_backup_file_missing))
                    return@withIOContext Result.failure()
                }
                restorer.restore(uri = uri ?: Uri.EMPTY, localFile = localFile)
                RestoreTrace.log(context, "restore job success")
                RestoreCheckpoint.clear(context)
                RestoreInFlight.clear(context)
                RestoreCrashCounts.clear(context)
                localFile?.delete()
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) {
                    RestoreTrace.log(context, "restore job canceled")
                    notifier.showRestoreError(context.getString(MR.strings.restoring_backup_canceled))
                    Result.success()
                } else if (e is SecurityException || e is FileNotFoundException) {
                    RestoreTrace.log(context, "restore input unreadable: ${e.message}")
                    notifier.showRestoreError(context.getString(MR.strings.restore_backup_file_missing))
                    Result.failure()
                } else {
                    Logger.e(e) { "Failed to restore backup" }
                    RestoreTrace.log(context, "restore job failed: ${e.stackTraceToString()}")
                    restorer.writeErrorLog()
                    notifier.showRestoreError(e.message)
                    Result.failure()
                }
            }
        }
    }

    companion object {
        private const val TAG = "BackupRestorer"
        private const val EXTRA_LOCAL_PATH = "local_path"

        /**
         * Copies the picked file into app storage first, while the picker grant is valid,
         * then starts the worker. The worker reads the local copy.
         */
        fun start(context: Context, uri: Uri) {
            val appContext = context.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val local = BackupRestoreInput.copyToLocal(appContext, uri)
                val data = Data.Builder()
                    .putString(BackupConst.EXTRA_URI, uri.toString())
                    .apply { if (local != null) putString(EXTRA_LOCAL_PATH, local.absolutePath) }
                    .build()
                val request = OneTimeWorkRequestBuilder<BackupRestoreJob>()
                    .addTag(TAG)
                    .setInputData(data)
                    .build()
                appContext.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
            }
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context) = context.workManager.jobIsRunning(TAG)
    }
}
