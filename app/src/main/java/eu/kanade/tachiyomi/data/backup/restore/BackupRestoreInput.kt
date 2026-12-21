package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File

/**
 * Copies the picked backup into app storage while the picker grant is valid, so a
 * worker restart after a process kill can still read the file.
 */
object BackupRestoreInput {
    private const val DIR_NAME = "restore"
    private const val PREFIX = "pending-"

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun copyToLocal(context: Context, uri: Uri): File? {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val dir = dir(context)
            dir.listFiles()?.filter { it.name.startsWith(PREFIX) }?.forEach { it.delete() }
            val target = File(dir, "$PREFIX${System.currentTimeMillis()}.bak")
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { inStream ->
                target.outputStream().use { out -> inStream.copyTo(out, 64 * 1024) }
            }
            target.takeIf { it.isFile && it.length() > 0 }
        }.getOrNull()
    }
}

/** Tracks the title index currently being restored, for crash-loop detection. */
object RestoreInFlight {
    private const val FILE_NAME = "inflight.txt"
    private fun file(context: Context) = File(BackupRestoreInput.dir(context), FILE_NAME)
    fun read(context: Context): Int? = runCatching { file(context).readText().trim().toIntOrNull() }.getOrNull()
    fun write(context: Context, index: Int) { runCatching { file(context).writeText(index.toString()) } }
    fun clear(context: Context) { runCatching { file(context).delete() } }
}

/** Counts how many times a given title index has crashed during restore. */
object RestoreCrashCounts {
    private const val FILE_NAME = "crashcounts.txt"
    private fun file(context: Context) = File(BackupRestoreInput.dir(context), FILE_NAME)
    fun read(context: Context): Map<Int, Int> = runCatching { parse(file(context).readText()) }.getOrNull() ?: emptyMap()

    /** Pure parser, exposed for unit tests. */
    fun parse(text: String): Map<Int, Int> = text.lines().mapNotNull { line ->
        val parts = line.split(":")
        val idx = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        val count = parts.getOrNull(1)?.toIntOrNull() ?: 0
        idx to count
    }.toMap()
    fun write(context: Context, index: Int, count: Int) {
        runCatching {
            val current = read(context).toMutableMap()
            current[index] = count
            file(context).writeText(current.entries.joinToString("\n") { "${it.key}:${it.value}" })
        }
    }
    fun clear(context: Context) { runCatching { file(context).delete() } }
}

/** Resume point for a restore, keyed by the backup file, written every batch of titles. */
object RestoreCheckpoint {
    private const val FILE_NAME = "checkpoint.txt"

    data class State(val key: String, val index: Int)

    private fun file(context: Context) = File(BackupRestoreInput.dir(context), FILE_NAME)

    fun read(context: Context): State? = runCatching { parse(file(context).readText()) }.getOrNull()

    /** Pure parser, exposed for unit tests. */
    fun parse(text: String): State? {
        val lines = text.lines()
        val key = lines.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val index = lines.getOrNull(1)?.toIntOrNull() ?: return null
        return State(key, index)
    }

    fun write(context: Context, key: String, index: Int) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText("$key\n$index\n")
            tmp.renameTo(target)
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
