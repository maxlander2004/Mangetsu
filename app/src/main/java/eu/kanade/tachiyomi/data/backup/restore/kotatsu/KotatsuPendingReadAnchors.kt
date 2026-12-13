package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import eu.kanade.tachiyomi.data.backup.models.BackupManga

/**
 * Keeps Kotatsu read anchors that could not be applied during restore (for example
 * because the source was down) so they can be retried on the next chapter sync.
 *
 * This is intentionally lightweight; a full database table is the long-term plan.
 */
object KotatsuPendingReadAnchors {
    private val anchors = mutableMapOf<Long, BackupManga>()

    fun put(mangaId: Long, anchor: BackupManga) {
        anchors[mangaId] = anchor
    }

    fun get(mangaId: Long): BackupManga? = anchors[mangaId]

    fun remove(mangaId: Long) {
        anchors.remove(mangaId)
    }
}
