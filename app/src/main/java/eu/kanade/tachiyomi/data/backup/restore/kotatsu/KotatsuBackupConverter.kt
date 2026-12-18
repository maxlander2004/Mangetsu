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
import eu.kanade.tachiyomi.source.kotatsu.KotatsuPublicUrlStore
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
 * Entries whose source has no equivalent here are still imported, under a placeholder source id,
 * so their title, read state and history are kept. They are listed as missing sources and can be
 * migrated afterwards.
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

        val sources = linkedMapOf<Long, BackupSource>()
        val mangas = mutableListOf<BackupManga>()

        // Match the Kotatsu source names in the backup to our embedded parsers first.
        // The stored name ("LAGOONSCANS") differs from the parser title ("Lagoon Scans"),
        // so a plain name compare drops most entries.
        val kotatsuByName = mangaById.values
            .map { it.source }
            .distinct()
            .mapNotNull { raw -> sourceManager.findKotatsuSource(raw)?.let { raw to it } }
            .toMap()

        // Enable any Kotatsu parser referenced by this backup before resolving, so a
        // parser the user had disabled is available again for the imported manga.
        sourceManager.enableKotatsuSources(kotatsuByName.values.map { it.kotatsuSource.name })
        val resolver = KotatsuSourceResolver(
            installedSources = sourceManager.getCatalogueSources(),
            availableExtensions = runCatching { extensionManager?.availableExtensionsFlow?.value }
                .getOrNull().orEmpty(),
        )

        mangaById.values.forEach { manga ->
            val resolved = kotatsuByName[manga.source]?.let { source ->
                KotatsuSourceResolver.Candidate(source.id, source.name, source.baseUrl)
            } ?: resolver.resolve(manga)
            // Keep the manga even when no parser matches, under a fixed placeholder id.
            // It then lands in the library so the user can migrate it to a source they
            // choose, instead of losing the title, read state and history.
            val candidate = resolved ?: KotatsuSourceResolver.Candidate(
                id = placeholderSourceId(manga.source),
                name = manga.source.ifBlank { manga.title },
                baseUrl = null,
            )
            if (resolved == null) {
                // The entry is still imported, under a placeholder source, so it is not
                // reported as "not imported". It appears in the missing-source list and
                // can be migrated to a source the user picks.
                sourceManager.registerStubSourceName(candidate.id, candidate.name)
            }

            sources.getOrPut(candidate.id) { BackupSource(name = candidate.name, sourceId = candidate.id) }

            if (manga.publicUrl.isNotBlank()) {
                runCatching {
                    Injekt.get<KotatsuPublicUrlStore>().put(
                        candidate.id,
                        manga.url.ifBlank { manga.publicUrl },
                        manga.publicUrl,
                    )
                }
            }

            val rows = favourites.filter { it.mangaId == manga.id }
            val historyForManga = historyByManga[manga.id].orEmpty()
            val historyEntry = historyForManga.firstOrNull()
            if (historyEntry != null) {
                Logger.d {
                    "Kotatsu history parsed: manga='${manga.title}' source='${manga.source}' " +
                        "mangaId=${manga.id} chapterId=${historyEntry.chapterId} page=${historyEntry.page} " +
                        "percent=${historyEntry.percent} updatedAt=${historyEntry.updatedAt}"
                }
            }
            val bookmarksForManga = bookmarksByManga[manga.id].orEmpty().flatMap { it.bookmarks }

            val chaptersFromIndex = index[manga.id]?.chapters?.toMutableList() ?: mutableListOf()

            // Only keep placeholder chapters for bookmarked entries, never for the
            // read anchor (read state is carried separately and resolved by position).
            bookmarksForManga.map { it.chapterId }.distinct().forEach { chapterId ->
                if (chapterId != 0L && chaptersFromIndex.none { it.id == chapterId }) {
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
            val lastReadChapter = chaptersFromIndex.firstOrNull { it.id == lastReadChapterId }
            val lastReadNumber = lastReadChapter?.number ?: 0f
            val lastReadIndex = chaptersFromIndex.indexOfFirst { it.id == lastReadChapterId }
            val lastReadDate = lastReadChapter?.uploadDate ?: 0L
            val lastReadPercent = historyEntry?.percent ?: 0f
            val lastReadChaptersCount = historyEntry?.chapters?.takeIf { it > 0 } ?: chaptersFromIndex.size
            val lastReadFoundInIndex = lastReadIndex >= 0 && chaptersFromIndex.getOrNull(lastReadIndex)?.id == lastReadChapterId
            // Determine chapter direction robustly. Kotatsu index is usually oldest-first,
            // but verify with upload dates, then numbers when > 0. Yokai uses 0 = newest.
            val oldestFirst = run {
                val dates = chaptersFromIndex.map { it.uploadDate }
                if (dates.count { it > 0L } >= 2) {
                    val first = dates.firstOrNull { it > 0L } ?: 0L
                    val last = dates.lastOrNull { it > 0L } ?: 0L
                    first <= last
                } else {
                    val nums = chaptersFromIndex.map { it.number }.filter { it > 0f }
                    if (nums.size >= 2) (nums.first() <= nums.last()) else true
                }
            }
            val computedPosition = if (lastReadFoundInIndex) {
                if (oldestFirst) lastReadIndex else (chaptersFromIndex.size - 1 - lastReadIndex)
            } else if (historyEntry != null && chaptersFromIndex.isNotEmpty()) {
                val count = chaptersFromIndex.size
                val idx = kotlin.math.ceil(lastReadPercent * count - 1e-6).toInt() - 1
                idx.coerceIn(0, count - 1)
            } else {
                -1
            }
            val lastPage = historyEntry?.page ?: 0
            // Kotatsu stores the real last-read time in `updated_at` (milliseconds),
            // independent of whether the anchor chapter is in the backup index.
            val lastReadTime = toEpochMillis(historyEntry?.updatedAt ?: 0L)

            val backupMangaEntry = BackupManga(
                    source = candidate.id,
                    url = manga.url.ifBlank { manga.publicUrl.ifBlank { manga.title } },
                    title = manga.title.ifBlank { manga.url },
                    author = manga.author?.takeIf { it.isNotBlank() },
                    genre = manga.tagTitles,
                    status = statusOf(manga.state),
                    thumbnailUrl = (manga.coverUrl ?: manga.largeCoverUrl)?.takeIf { it.isNotBlank() },
                    altTitle = manga.altTitle?.takeIf { it.isNotBlank() },
                    dateAdded = toEpochMillis(
                        rows.firstOrNull()?.createdAt?.takeIf { it > 0 }
                            ?: historyEntry?.createdAt?.takeIf { it > 0 }
                            ?: bookmarksForManga.firstOrNull()?.createdAt?.takeIf { it > 0 }
                            ?: System.currentTimeMillis(),
                    ),
                    chapters = chaptersFromIndex.mapIndexed { order, chapter ->
                        val url = chapter.url.ifBlank { chapter.id.toString() }
                        val isLastRead = chapter.id == lastReadChapterId
                        val isBookmarked = chapter.id in bookmarkedChapterIds
                        val bookmarkPage = bookmarksForManga.firstOrNull { it.chapterId == chapter.id }?.page ?: 0
                        // Position-based read state: mark every chapter strictly older than
                        // the last-read chapter as read, regardless of chapter numbers.
                        val isOlderThanAnchor = if (lastReadFoundInIndex) {
                            if (oldestFirst) order < lastReadIndex else order > lastReadIndex
                        } else {
                            false
                        }
                        val read = when {
                            isLastRead -> lastReadPercent >= 0.99f
                            isOlderThanAnchor -> true
                            else -> false
                        }
                        // Yokai convention: sourceOrder 0 = newest.
                        val yokaiSourceOrder = if (oldestFirst) {
                            (chaptersFromIndex.size - 1 - order)
                        } else {
                            order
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
                            dateUpload = toEpochMillis(chapter.uploadDate),
                            chapterNumber = chapter.number,
                            sourceOrder = yokaiSourceOrder,
                        )
                    },
                    categories = rows.mapNotNull { categoryOrders[it.categoryId] }.distinct().sorted(),
                    history = if (lastReadTime > 0L && lastReadChapter != null && lastReadChapter.url.isNotBlank()) {
                        listOf(
                            BackupHistory(
                                url = lastReadChapter.url,
                                lastRead = lastReadTime,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                ).apply {
                    // Carry the last-read anchor for a post-sync pass.
                    kotatsuLastReadAnchorChapterId = historyEntry?.chapterId ?: 0L
                    kotatsuLastReadAnchorUrl = lastReadChapter?.url?.takeIf { it.isNotBlank() }
                    kotatsuLastReadAnchorName = lastReadChapter?.name?.takeIf { it.isNotBlank() }
                    kotatsuLastReadAnchorNumber = lastReadNumber
                    kotatsuLastReadAnchorPositionFromOldest = computedPosition
                    kotatsuLastReadPage = lastPage
                    kotatsuLastReadPercent = lastReadPercent
                    kotatsuLastReadChaptersCount = lastReadChaptersCount
                    kotatsuLastReadAt = lastReadTime
                }
            mangas.add(backupMangaEntry)
        }

        return Backup(
            backupManga = mangas,
            backupCategories = categories.mapIndexed { position, category ->
                BackupCategory(name = category.title.ifBlank { "Category $position" }, order = position)
            },
            backupSources = sources.values.toList(),
        )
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

    /** A stable, negative source id for a Kotatsu source this build does not have. */
    private fun placeholderSourceId(sourceName: String): Long {
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest("kotatsu-unmatched:${sourceName.lowercase()}".toByteArray())
        val value = (0..7).fold(0L) { acc, i -> (acc shl 8) or (digest[i].toLong() and 0xff) }
        return -((value and Long.MAX_VALUE) or 1L)
    }

    private fun toEpochMillis(value: Long): Long = KotatsuTimestamps.toEpochMillis(value)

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
