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
        val plain = exception.stackTraceToString().take(PLAIN_TEXT_LIMIT)
        val base = Intent(applicationContext, activity).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }

        // Try the full JSON form first, then fall back to the plain string. A very big
        // throwable can fail to serialize or exceed the Binder transaction limit.
        val fullIntent = Intent(base).apply {
            runCatching {
                encodeThrowable(exception)?.let { putExtra(INTENT_EXTRA, it) }
            }
            putExtra(INTENT_EXTRA_PLAIN, plain)
        }
        if (runCatching { applicationContext.startActivity(fullIntent) }.isSuccess) return

        val plainIntent = Intent(base).apply {
            putExtra(INTENT_EXTRA_PLAIN, plain)
        }
        runCatching { applicationContext.startActivity(plainIntent) }
    }

    private fun encodeThrowable(exception: Throwable): String? =
        runCatching { Json.encodeToString(ThrowableSerializer, exception) }.getOrNull()

    companion object {
        private const val INTENT_EXTRA = "Throwable"
        private const val INTENT_EXTRA_PLAIN = "ThrowableText"
        private const val PLAIN_TEXT_LIMIT = 64_000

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

        fun getThrowableFromIntent(intent: Intent, context: Context? = null): Throwable? {
            val fromJson = runCatching {
                val raw = intent.getStringExtra(INTENT_EXTRA) ?: return@runCatching null
                Json.decodeFromString(ThrowableSerializer, raw)
            }.onFailure {
                Logger.e(it) { "Wasn't able to decode throwable from intent" }
            }.getOrNull()
            if (fromJson != null) return fromJson

            // Fallback: show the plain message and stack string saved with the intent.
            val plain = runCatching { intent.getStringExtra(INTENT_EXTRA_PLAIN) }.getOrNull()
            if (!plain.isNullOrBlank()) {
                return Throwable(message = plain)
            }

            // Last fallback: the crash file written by the handler.
            val fileText = if (context != null) runCatching {
                val f = java.io.File(context.filesDir, LAST_CRASH_FILE)
                if (f.exists()) f.readText() else null
            }.getOrNull() else null
            return if (!fileText.isNullOrBlank()) Throwable(message = fileText) else null
        }
    }
}
