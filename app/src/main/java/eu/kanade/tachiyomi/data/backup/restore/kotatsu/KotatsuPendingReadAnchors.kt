package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import android.content.Context
import androidx.core.content.edit
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

/**
 * A persisted Kotatsu read anchor that could not be applied during restore (for
 * example because the source was down) so it can be retried on the next chapter
 * sync, even after the app is restarted.
 */
@Serializable
data class PendingReadAnchor(
    val mangaId: Long,
    val kotatsuLastReadAnchorChapterId: Long = 0L,
    val kotatsuLastReadAnchorUrl: String? = null,
    val kotatsuLastReadAnchorName: String? = null,
    val kotatsuLastReadAnchorNumber: Float = 0f,
    val kotatsuLastReadAnchorPositionFromOldest: Int = -1,
    val kotatsuLastReadPage: Int = 0,
    val kotatsuLastReadPercent: Float = 0f,
    val chaptersCount: Int = 0,
    val historyLastRead: Long = 0L,
    // Real last-read time from the Kotatsu backup (`updated_at`, in milliseconds).
    // Kept apart from historyLastRead so it is written even when the anchor
    // chapter was not found in the backup index.
    val kotatsuLastReadAt: Long = 0L,
    val attempts: Int = 0,
    val lastFailureReason: String? = null,
)

/**
 * Keeps Kotatsu read anchors that could not be applied during restore so they
 * can be retried on the next chapter sync. The anchors are stored in
 * SharedPreferences so they survive an app restart.
 */
object KotatsuPendingReadAnchors {
    private const val PREFS_NAME = "kotatsu_pending_read_anchors"
    private val json: Json by injectLazy()

    private fun prefs() =
        Injekt.get<android.app.Application>().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun put(mangaId: Long, anchor: BackupManga) {
        val historyLastRead = anchor.history.firstOrNull { it.lastRead > 0 }?.lastRead ?: 0L
        val lastReadAt = anchor.kotatsuLastReadAt.takeIf { it > 0 } ?: historyLastRead
        put(
            PendingReadAnchor(
                mangaId = mangaId,
                kotatsuLastReadAnchorChapterId = anchor.kotatsuLastReadAnchorChapterId,
                kotatsuLastReadAnchorUrl = anchor.kotatsuLastReadAnchorUrl,
                kotatsuLastReadAnchorName = anchor.kotatsuLastReadAnchorName,
                kotatsuLastReadAnchorNumber = anchor.kotatsuLastReadAnchorNumber,
                kotatsuLastReadAnchorPositionFromOldest = anchor.kotatsuLastReadAnchorPositionFromOldest,
                kotatsuLastReadPage = anchor.kotatsuLastReadPage,
                kotatsuLastReadPercent = anchor.kotatsuLastReadPercent,
                chaptersCount = if (anchor.kotatsuLastReadChaptersCount > 0) anchor.kotatsuLastReadChaptersCount else anchor.chapters.size,
                historyLastRead = historyLastRead,
                kotatsuLastReadAt = lastReadAt,
            ),
        )
    }

    fun put(anchor: PendingReadAnchor) {
        val encoded = json.encodeToString(anchor)
        prefs().edit { putString(anchor.mangaId.toString(), encoded) }
    }

    fun get(mangaId: Long): PendingReadAnchor? {
        val raw = prefs().getString(mangaId.toString(), null) ?: return null
        return try {
            json.decodeFromString<PendingReadAnchor>(raw)
        } catch (e: Exception) {
            null
        }
    }

    fun remove(mangaId: Long) {
        prefs().edit { remove(mangaId.toString()) }
    }

    private val cleanupDone = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Removes pending entries whose manga no longer exists. Runs once per process. */
    fun cleanupStaleIfNeeded() {
        if (!cleanupDone.compareAndSet(false, true)) return
        runCatching {
            val existing = kotlinx.coroutines.runBlocking { uy.kohesive.injekt.Injekt.get<yokai.domain.manga.interactor.GetManga>().awaitAll() }.map { it.id }.toSet()
            prefs().all.keys.forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                if (id !in existing) remove(id)
            }
        }
    }

    /** All pending manga ids, for cleanup or reporting. */
    fun allIds(): Set<Long> = prefs().all.keys.mapNotNull { it.toLongOrNull() }.toSet()
}