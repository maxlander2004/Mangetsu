package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import eu.kanade.tachiyomi.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/** Keeps the last 200 source errors in memory and in a small file the user can share. */
object SourceErrorLog {

    private const val MAX = 200
    private const val DIR = "logs"
    private const val FILE = "source_errors.txt"

    private val entries = ConcurrentLinkedQueue<String>()

    fun log(context: Context?, source: String, method: String, url: String, error: Throwable) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val stack = error.stackTraceToString().lineSequence().take(8).joinToString("\n")
        val className = error::class.qualifiedName ?: error::class.java.name
        val text = "$time source=$source method=$method url=$url\n${error.detailMessage()}\nclass=$className\n$stack\n---"
        while (entries.size >= MAX) {
            entries.poll()
        }
        entries.add(text)
        val app = context?.applicationContext ?: return
        runCatching {
            val dir = File(app.filesDir, DIR).apply { mkdirs() }
            val file = File(dir, FILE)
            val lines = if (file.exists()) file.readLines().toMutableList() else mutableListOf()
            lines.addAll(text.lineSequence())
            while (lines.size > MAX * 12) {
                lines.removeAt(0)
            }
            file.writeText(lines.joinToString("\n"))
        }
    }

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }
        val file = File(dir, FILE)
        if (!file.exists()) {
            val seed = entries.joinToString("\n")
            file.writeText(if (seed.isBlank()) "No source errors recorded yet.\n" else seed)
        }
        return file
    }

    fun share(context: Context) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                context.applicationContext,
                BuildConfig.APPLICATION_ID + ".provider",
                file(context),
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Mangetsu source errors")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share source error log"))
        }
    }
}
