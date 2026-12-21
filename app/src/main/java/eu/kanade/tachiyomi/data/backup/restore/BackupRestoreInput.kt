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

/** Resume point for a restore, keyed by the backup file, written every batch of titles. */
object RestoreCheckpoint {
    private const val FILE_NAME = "checkpoint.txt"

    data class State(val key: String, val index: Int)

    private fun file(context: Context) = File(BackupRestoreInput.dir(context), FILE_NAME)

    fun read(context: Context): State? = runCatching {
        val lines = file(context).readLines()
        val key = lines.getOrNull(0) ?: return null
        val index = lines.getOrNull(1)?.toIntOrNull() ?: return null
        State(key, index)
    }.getOrNull()

    fun write(context: Context, key: String, index: Int) {
        runCatching { file(context).writeText("$key\n$index\n") }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
