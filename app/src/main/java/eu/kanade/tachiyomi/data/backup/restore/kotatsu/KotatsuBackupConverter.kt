package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupManga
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
    private val sourceManager: SourceManager,
    private val extensionManager: ExtensionManager? = null,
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
        val historyEntries = decodeSection<KotatsuHistory>(sections, "history")
        val bookmarkEntries = decodeSection<KotatsuBookmarkEntry>(sections, "bookmarks")

        // Collect every manga referenced by any section so history-only or bookmark-only
        // titles are not dropped.
        val mangaById = linkedMapOf<Long, KotatsuManga>()
        favourites.forEach { it.manga?.let { manga -> mangaById[manga.id] = manga } }
        historyEntries.forEach { it.manga?.let { manga -> mangaById[manga.id] = manga } }
        bookmarkEntries.forEach { it.manga?.let { manga -> mangaById[manga.id] = manga } }

        val historyByManga = historyEntries.groupBy { it.mangaId }
        val bookmarksByManga = bookmarkEntries.groupBy { it.manga?.id ?: 0L }

        val categoryOrders = categories.mapIndexed { position, category -> category.categoryId to position }.toMap()

        val unmatched = mutableListOf<String>()
        val sources = linkedMapOf<Long, BackupSource>()
        val mangas = mutableListOf<BackupManga>()

        // Enable any Kotatsu parser referenced by this backup before resolving, so a
        // parser the user had disabled is available again for the imported manga.
        mangaById.values.map { it.source }.distinct().forEach { sourceName ->
            sourceManager.ensureKotatsuSourceEnabled(sourceName)
        }
        val resolver = KotatsuSourceResolver(
            installedSources = sourceManager.getCatalogueSources(),
            availableExtensions = runCatching { extensionManager?.availableExtensionsFlow?.value }
                .getOrNull().orEmpty(),
        )

        mangaById.values.forEach { manga ->
            val candidate = resolver.resolve(manga)
            if (candidate == null) {
                unmatched.add("${manga.title} (${manga.source.ifBlank { "unknown source" }})")
                return@forEach
            }

            sources.getOrPut(candidate.id) { BackupSource(name = candidate.name, sourceId = candidate.id) }

            val rows = favourites.filter { it.mangaId == manga.id }
            val historyForManga = historyByManga[manga.id].orEmpty()
            val historyEntry = historyForManga.firstOrNull()
            val bookmarksForManga = bookmarksByManga[manga.id].orEmpty().flatMap { it.bookmarks }

            val chaptersFromIndex = index[manga.id]?.chapters?.toMutableList() ?: mutableListOf()

            // Ensure chapters referenced by history/bookmarks exist even when the manga is
            // not in the favourites index, so progress and bookmarks can be stored.
            val referencedChapterIds = buildSet {
                historyEntry?.chapterId?.takeIf { it != 0L }?.let { add(it) }
                bookmarksForManga.mapTo(this) { it.chapterId }
            }
            referencedChapterIds.forEach { chapterId ->
                if (chaptersFromIndex.none { it.id == chapterId }) {
                    chaptersFromIndex.add(
                        KotatsuChapter(
                            id = chapterId,
                            name = "",
                            number = 0f,
                            url = chapterId.toString(),
                        ),
                    )
                }
            }

            val bookmarkedChapterIds = bookmarksForManga.map { it.chapterId }.toSet()
            val lastReadChapterId = historyEntry?.chapterId ?: 0L
            val lastReadNumber = chaptersFromIndex.firstOrNull { it.id == lastReadChapterId }?.number ?: 0f
            val lastReadIndex = chaptersFromIndex.indexOfFirst { it.id == lastReadChapterId }
            val lastReadDate = chaptersFromIndex.firstOrNull { it.id == lastReadChapterId }?.uploadDate ?: 0L
            val lastReadPercent = historyEntry?.percent ?: 0f
            val lastReadFoundInIndex = lastReadIndex >= 0 && chaptersFromIndex.getOrNull(lastReadIndex)?.id == lastReadChapterId

            val lastPage = historyEntry?.page ?: 0

            mangas.add(
                BackupManga(
                    source = candidate.id,
                    url = manga.url.ifBlank { manga.publicUrl.ifBlank { manga.title } },
                    title = manga.title.ifBlank { manga.url },
                    author = manga.author?.takeIf { it.isNotBlank() },
                    genre = manga.tagTitles,
                    status = statusOf(manga.state),
                    thumbnailUrl = (manga.coverUrl ?: manga.largeCoverUrl)?.takeIf { it.isNotBlank() },
                    dateAdded = (
                        rows.firstOrNull()?.createdAt?.takeIf { it > 0 }
                            ?: historyEntry?.createdAt?.takeIf { it > 0 }
                            ?: bookmarksForManga.firstOrNull()?.createdAt?.takeIf { it > 0 }
                            ?: System.currentTimeMillis() / 1000L
                        ) * 1000L,
                    chapters = chaptersFromIndex.mapIndexed { order, chapter ->
                        val url = chapter.url.ifBlank { chapter.id.toString() }
                        val isLastRead = chapter.id == lastReadChapterId
                        val isBookmarked = chapter.id in bookmarkedChapterIds
                        val bookmarkPage = bookmarksForManga.firstOrNull { it.chapterId == chapter.id }?.page ?: 0
                        val read = when {
                            // A chapter that was only partially read stays in-progress.
                            isLastRead -> lastReadPercent >= 0.99f
                            // Earlier chapters in the same list are fully read.
                            lastReadNumber > 0f && chapter.number > 0f && chapter.number < lastReadNumber -> true
                            // Fall back to index order only when the history chapter really
                            // exists in the restored index, so we do not mark every chapter.
                            lastReadNumber <= 0f && lastReadFoundInIndex && order < lastReadIndex -> true
                            else -> false
                        }
                        BackupChapter(
                            url = url,
                            name = chapter.name.ifBlank {
                                if (chapter.number > 0f) "Chapter ${chapter.number}" else ""
                            },
                            scanlator = chapter.scanlator?.takeIf { it.isNotBlank() },
                            read = read,
                            bookmark = isBookmarked,
                            lastPageRead = if (isLastRead) lastPage else if (isBookmarked) bookmarkPage else 0,
                            dateUpload = chapter.uploadDate * 1000L,
                            chapterNumber = chapter.number,
                            sourceOrder = order,
                        )
                    },
                    categories = rows.mapNotNull { categoryOrders[it.categoryId] }.distinct().sorted(),
                    history = if (historyEntry != null) {
                        val lastReadChapter = chaptersFromIndex.firstOrNull { it.id == lastReadChapterId }
                        val historyUrl = lastReadChapter?.url?.ifBlank { lastReadChapter.id.toString() }
                            ?: lastReadChapterId.toString()
                        listOf(
                            BackupHistory(
                                url = historyUrl,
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
        private val SECTIONS = setOf("categories", "favourites", "history", "index", "bookmarks")

        fun create(): KotatsuBackupConverter {
            val sourceManager = Injekt.get<SourceManager>()
            val extensionManager = runCatching { Injekt.get<ExtensionManager>() }.getOrNull()
            return KotatsuBackupConverter(
                sourceManager = sourceManager,
                extensionManager = extensionManager,
            )
        }
    }
}
