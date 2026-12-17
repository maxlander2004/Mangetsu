package eu.kanade.tachiyomi.source.bundle

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.ExtensionManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

class ParserBundleUpdateWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val result = ParserBundleLoader.checkForUpdate(applicationContext)
        ParserBundleLoader.markChecked(applicationContext)
        runCatching { Injekt.get<ExtensionManager>().refreshInstalledExtensions() }
        if (result.changed) {
            notifyUpdated(applicationContext, result.version)
        }
        return if (result.error == null || result.error == "Up to date" || result.error == "No manifest URL") {
            Result.success()
        } else {
            Result.retry()
        }
    }

    private fun notifyUpdated(context: Context, version: Long) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel("parser_bundle", "Sources", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val notification = NotificationCompat.Builder(context, "parser_bundle")
            .setSmallIcon(R.drawable.ic_mangetsu_notification)
            .setContentTitle("Sources updated")
            .setContentText("Restart Mangetsu to apply the new parsers.")
            .setAutoCancel(true)
            .build()
        manager.notify(42, notification)
    }

    companion object {
        private const val WORK_NAME = "parser_bundle_update"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ParserBundleUpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}