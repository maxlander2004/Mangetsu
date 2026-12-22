package eu.kanade.tachiyomi.source.bundle

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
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
        if (result.error == "App too old") {
            notifyAppTooOld(applicationContext)
        } else if (result.changed) {
            notifyUpdated(applicationContext, result.changedSources)
        }
        return if (result.error == null || result.error == "Up to date" || result.error == "No manifest URL") {
            Result.success()
        } else if (result.error == "App too old") {
            Result.success()
        } else {
            Result.retry()
        }
    }

    private fun notifyUpdated(context: Context, changedSources: List<String>) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel("parser_bundle", "Sources", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val text = notificationText(changedSources)
        val notification = NotificationCompat.Builder(context, "parser_bundle")
            .setSmallIcon(R.drawable.ic_mangetsu_notification)
            .setContentTitle("Sources updated")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        manager.notify(42, notification)
    }

    private fun notifyAppTooOld(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel("parser_bundle", "Sources", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val text = "A new app version is required to receive source updates."
        val notification = NotificationCompat.Builder(context, "parser_bundle")
            .setSmallIcon(R.drawable.ic_mangetsu_notification)
            .setContentTitle("Update Mangetsu")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        manager.notify(43, notification)
    }

    companion object {
        fun notificationText(changedSources: List<String>): String =
            if (changedSources.isNotEmpty()) "Updated: " + changedSources.joinToString(", ")
            else "Sources updated. Changes apply automatically."

        private const val WORK_NAME = "parser_bundle_update"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ParserBundleUpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}