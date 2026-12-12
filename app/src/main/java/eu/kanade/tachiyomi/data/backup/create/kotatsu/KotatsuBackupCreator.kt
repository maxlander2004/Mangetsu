package eu.kanade.tachiyomi.data.backup.create.kotatsu

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuCategory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuFavourite
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuChapter
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuIndexEntry
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuHistory
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuBookmark
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuBookmarkEntry
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.kotatsuJson
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class KotatsuBackupCreator(
    private val sourceManager: SourceManager = Injekt.get(),
) {

    fun create(backup: Backup, out: OutputStream) {
        val zip = ZipOutputStream(out)
        try {
            // categories
            val categories = backup.backupCategories.mapIndexed { index, c ->
                KotatsuCategory(
                    categoryId = index.toLong() + 1,
                    sortKey = index,
                    title = c.name,
                )
            }
            writeSection(zip, "categories", categories)

            // Build manga id map (use BackupManga url hash to stay stable within file)
            val mangaIdOf = mutableMapOf<BackupManga, Long>()
            backup.backupManga.forEachIndexed { i, m -> mangaIdOf[m] = (i + 1).toLong() }

            // favourites
            val favourites = backup.backupManga.map { m ->
                val sourceName = resolveSourceName(m.source)
                val catIds = m.categories.ifEmpty { listOf(0) }
                catIds.map { catOrder ->
                    KotatsuFavourite(
                        mangaId = mangaIdOf[m] ?: 0L,
                        categoryId = catOrder.toLong(),
                        createdAt = m.dateAdded / 1000L,
                        manga = KotatsuManga(
                            id = mangaIdOf[m] ?: 0L,
                            title = m.title,
                            url = m.url,
                            publicUrl = m.url,
                            coverUrl = m.thumbnailUrl,
                            largeCoverUrl = m.thumbnailUrl,
                            state = null,
                            author = m.author,
                            source = sourceName,
                            tags = emptyList(),
                        ),
                    )
                }
            }.flatten()
            writeSection(zip, "favourites", favourites)

            // index (chapters)
            val indexEntries = backup.backupManga.map { m ->
                KotatsuIndexEntry(
                    mangaId = mangaIdOf[m] ?: 0L,
                    chapters = m.chapters.mapIndexed { order, ch ->
                        KotatsuChapter(
                            id = (order + 1).toLong(),
                            name = ch.name,
                            number = ch.chapterNumber,
                            url = ch.url,
                            scanlator = ch.scanlator,
                            uploadDate = ch.dateUpload / 1000L,
                        )
                    },
                )
            }
            writeSection(zip, "index", indexEntries)

            // history
            val history = backup.backupManga.flatMap { m ->
                m.history.map { h ->
                    KotatsuHistory(
                        mangaId = mangaIdOf[m] ?: 0L,
                        createdAt = h.lastRead / 1000L,
                        updatedAt = h.lastRead / 1000L,
                        chapterId = 0L,
                        page = 0,
                        percent = 0f,
                        chapters = 0,
                        manga = null,
                    )
                }
            }
            writeSection(zip, "history", history)

            // bookmarks -> KotatsuBookmarkEntry per manga
            val bookmarks = backup.backupManga.mapNotNull { m ->
                val bms = m.chapters.filter { it.bookmark }.map { ch ->
                    KotatsuBookmark(
                        mangaId = mangaIdOf[m] ?: 0L,
                        pageId = 0L,
                        chapterId = 0L,
                        page = 0,
                        scroll = 0,
                        imageUrl = "",
                        createdAt = 0L,
                        percent = 0f,
                    )
                }
                if (bms.isEmpty()) null else KotatsuBookmarkEntry(
                    manga = null,
                    tags = emptyList(),
                    bookmarks = bms,
                )
            }
            writeSection(zip, "bookmarks", bookmarks)
        } finally {
            zip.close()
        }
    }

    private fun resolveSourceName(sourceId: Long): String {
        val source = runCatching { sourceManager.get(sourceId) }.getOrNull()
        return (source as? KotatsuCatalogueSource)?.name ?: ""
    }

    private inline fun <reified T> writeSection(zip: ZipOutputStream, name: String, value: T) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(kotatsuJson.encodeToString(value).toByteArray())
        zip.closeEntry()
    }
}
