package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.model.SManga
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.serialization.decodeFromString
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Converts a Kotatsu / Kotatsu Redo `.bk.zip` backup into the model used by the restore pipeline,
 * so the existing restore flow handles the import.
 *
 * Entries whose source has no equivalent here are not imported; they are reported through
 * [Backup.unmatchedEntries] so the restore dialog can list them before anything is written.
 */
class KotatsuBackupConverter(
    private val resolver: KotatsuSourceResolver,
) {

    fun convert(archive: InputStream): Backup {
        return try {
            convertInternal(archive)
        } catch (e: Exception) {
            Logger.e(e) { "Unable to convert Kotatsu backup" }
            Backup(emptyList())
        }
    }

    private fun convertInternal(archive: InputStream): Backup {
        val sections = readSections(archive)
        val categories = decodeSection<KotatsuCategory>(sections, "categories").sortedBy { it.sortKey }
        val favourites = decodeSection<KotatsuFavourite>(sections, "favourites")
        val index = decodeSection<KotatsuIndexEntry>(sections, "index").associateBy { it.mangaId }
        val history = decodeSection<KotatsuHistory>(sections, "history").associateBy { it.mangaId }

        // A manga is stored once per category it is in, so the favourites are merged by manga id.
        // Restore matches a manga's categories by a category's order, hence the list position.
        val categoryOrders = categories.mapIndexed { position, category -> category.categoryId to position }.toMap()

        val unmatched = mutableListOf<String>()
        val sources = linkedMapOf<Long, BackupSource>()
        val mangas = mutableListOf<BackupManga>()

        favourites.groupBy { it.mangaId }.values.forEach { rows ->
            val manga = rows.firstNotNullOfOrNull { it.manga } ?: return@forEach
            val candidate = resolver.resolve(manga)
            if (candidate == null) {
                unmatched.add("${manga.title} (${manga.source.ifBlank { "unknown source" }})")
                return@forEach
            }

            sources.getOrPut(candidate.id) { BackupSource(name = candidate.name, sourceId = candidate.id) }

            val chapters = index[manga.id]?.chapters.orEmpty()
            val historyEntry = history[manga.id]
            val lastRead = chapters.firstOrNull { it.id == historyEntry?.chapterId }
            val lastReadIndex = if (lastRead != null) chapters.indexOf(lastRead) else -1
            val lastReadNumber = lastRead?.number ?: 0f
            val lastReadDate = lastRead?.uploadDate ?: 0L

            mangas.add(
                BackupManga(
                    source = candidate.id,
                    url = manga.url.ifBlank { manga.publicUrl.ifBlank { manga.title } },
                    title = manga.title.ifBlank { manga.url },
                    author = manga.author?.takeIf { it.isNotBlank() },
                    genre = manga.tagTitles,
                    status = statusOf(manga.state),
                    thumbnailUrl = (manga.coverUrl ?: manga.largeCoverUrl)?.takeIf { it.isNotBlank() },
                    dateAdded = (rows.first().createdAt.takeIf { it > 0 } ?: System.currentTimeMillis() / 1000L) * 1000L,
                    chapters = chapters.mapIndexed { order, chapter ->
                        val url = chapter.url.ifBlank { chapter.id.toString() }
                        val isLastRead = chapter.id == historyEntry?.chapterId
                        // Preserve read state: chapters up to and including the last read one
                        // are marked read; the rest stay unread.
                        val read = isLastRead ||
                            (lastReadNumber > 0f && chapter.number > 0f && chapter.number <= lastReadNumber) ||
                            (lastReadNumber <= 0f && lastReadIndex >= 0 && order <= lastReadIndex) ||
                            (lastReadIndex < 0 && lastReadDate > 0 && chapter.uploadDate > 0 && chapter.uploadDate < lastReadDate)
                        BackupChapter(
                            url = url,
                            name = chapter.name.ifBlank { url },
                            scanlator = chapter.scanlator?.takeIf { it.isNotBlank() },
                            read = read,
                            lastPageRead = if (isLastRead) historyEntry?.page ?: 0 else 0,
                            dateUpload = chapter.uploadDate * 1000L,
                            chapterNumber = chapter.number,
                            sourceOrder = order,
                        )
                    },
                    categories = rows.mapNotNull { categoryOrders[it.categoryId] }.distinct().sorted(),
                    history = if (historyEntry != null && lastRead != null) {
                        listOf(
                            BackupHistory(
                                url = lastRead.url.ifBlank { lastRead.id.toString() },
                                lastRead = historyEntry.updatedAt * 1000L,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                ),
            )
        }

        return Backup(
            backupManga = mangas,
            backupCategories = categories.mapIndexed { position, category ->
                BackupCategory(name = category.title.ifBlank { "Category $position" }, order = position)
            },
            backupSources = sources.values.toList(),
        ).also { it.unmatchedEntries = unmatched }
    }

    /** Reads the sections the import needs and leaves the rest (settings, covers, ...) in the zip. */
    private fun readSections(archive: InputStream): Map<String, String> {
        val sections = mutableMapOf<String, String>()
        ZipInputStream(archive.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.substringAfterLast('/').substringBeforeLast('.')
                if (name in SECTIONS) sections[name] = zip.readBytes().decodeToString()
            }
        }
        return sections
    }

    private inline fun <reified T> decodeSection(sections: Map<String, String>, name: String): List<T> {
        val raw = sections[name] ?: return emptyList()
        return try {
            kotatsuJson.decodeFromString<List<T>>(raw)
        } catch (e: Exception) {
            Logger.e(e) { "Unable to read the Kotatsu '$name' section" }
            emptyList()
        }
    }

    private fun statusOf(state: String?): Int = when (state?.uppercase()) {
        "ONGOING" -> SManga.ONGOING
        "FINISHED" -> SManga.COMPLETED
        "ABANDONED", "CANCELLED" -> SManga.CANCELLED
        "HIATUS", "PAUSED" -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    companion object {
        private val SECTIONS = setOf("categories", "favourites", "history", "index")

        fun create(): KotatsuBackupConverter {
            val sourceManager = Injekt.get<SourceManager>()
            val extensionManager = Injekt.get<ExtensionManager>()
            return KotatsuBackupConverter(
                KotatsuSourceResolver(
                    installedSources = sourceManager.getCatalogueSources(),
                    availableExtensions = runCatching { extensionManager.availableExtensionsFlow.value }
                        .getOrDefault(emptyList()),
                ),
            )
        }
    }
}
