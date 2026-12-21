package eu.kanade.tachiyomi.ui.crash

import android.content.Context
import android.content.Intent
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.util.RestoreTrace
import eu.kanade.tachiyomi.util.system.e
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlin.system.exitProcess

class GlobalExceptionHandler private constructor(
    private val applicationContext: Context,
    private val defaultHandler: Thread.UncaughtExceptionHandler,
    private val activityToBeLaunched: Class<*>,
) : Thread.UncaughtExceptionHandler {

    object ThrowableSerializer : KSerializer<Throwable> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("Throwable", PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): Throwable =
            Throwable(message = decoder.decodeString())

        override fun serialize(encoder: Encoder, value: Throwable) =
            encoder.encodeString(value.stackTraceToString())
    }

    override fun uncaughtException(thread: Thread, exception: Throwable) {
        try {
            Logger.e(exception)
            runCatching {
                RestoreTrace.log(
                    applicationContext,
                    "uncaught exception on thread ${thread.name}:\n${exception.stackTraceToString()}",
                )
            }
            // File-based fallback so a launch failure can be diagnosed without adb.
            runCatching {
                val f = java.io.File(applicationContext.filesDir, LAST_CRASH_FILE)
                f.writeText(
                    "thread=${thread.name}\ntime=${System.currentTimeMillis()}\n${exception.stackTraceToString()}",
                )
            }
            launchActivity(applicationContext, activityToBeLaunched, exception)
            exitProcess(0)
        } catch (_: Exception) {
            defaultHandler.uncaughtException(thread, exception)
        }
    }

    private fun launchActivity(
        applicationContext: Context,
        activity: Class<*>,
        exception: Throwable,
    ) {
        val intent = Intent(applicationContext, activity).apply {
            putExtra(INTENT_EXTRA, Json.encodeToString(ThrowableSerializer, exception))
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        applicationContext.startActivity(intent)
    }

    companion object {
        private const val INTENT_EXTRA = "Throwable"

        const val LAST_CRASH_FILE = "last_crash.txt"

        fun initialize(
            applicationContext: Context,
            activityToBeLaunched: Class<*>,
        ) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            val handler = GlobalExceptionHandler(
                applicationContext,
                previous ?: Thread.UncaughtExceptionHandler { _, _ -> },
                activityToBeLaunched,
            )
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }

        fun getThrowableFromIntent(intent: Intent): Throwable? {
            return try {
                Json.decodeFromString(ThrowableSerializer, intent.getStringExtra(INTENT_EXTRA)!!)
            } catch (e: Exception) {
                Logger.e(e) { "Wasn't able to retrieve throwable from intent" }
                null
            }
        }
    }
}
