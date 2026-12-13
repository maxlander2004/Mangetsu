package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.database.models.MangaCategory
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.library.CustomMangaManager
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithSource
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.util.chapter.ChapterUtil
import eu.kanade.tachiyomi.util.manga.MangaUtil
import eu.kanade.tachiyomi.util.system.launchNow
import kotlin.math.max
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.data.DatabaseHandler
import yokai.domain.category.interactor.GetCategories
import yokai.domain.category.interactor.SetMangaCategories
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.InsertChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.history.interactor.GetHistory
import yokai.domain.history.interactor.UpsertHistory
import yokai.domain.library.custom.model.CustomMangaInfo
import yokai.domain.manga.interactor.GetExcludedScanlators
import yokai.domain.manga.interactor.GetManga
import yokai.domain.manga.interactor.InsertManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.track.interactor.GetTrack
import yokai.domain.track.interactor.InsertTrack

class MangaBackupRestorer(
    private val customMangaManager: CustomMangaManager = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val handler: DatabaseHandler = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val insertChapter: InsertChapter = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val insertManga: InsertManga = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    private val upsertHistory: UpsertHistory = Injekt.get(),
    private val getTrack: GetTrack = Injekt.get(),
    private val insertTrack: InsertTrack = Injekt.get(),
    private val getExcludedScanlators: GetExcludedScanlators = Injekt.get(),
) {
    suspend fun restoreManga(
        backupManga: BackupManga,
        backupCategories: List<BackupCategory>,
        onComplete: (Manga) -> Unit,
        onError: (Manga, Throwable) -> Unit,
    ) {
        val manga = backupManga.getMangaImpl()
        val chapters = backupManga.getChaptersImpl()
        val categories = backupManga.categories
        val history =
            backupManga.brokenHistory.map { BackupHistory(it.url, it.lastRead, it.readDuration) } + backupManga.history
        val tracks = backupManga.getTrackingImpl()
        val customManga = backupManga.getCustomMangaInfo()
        val filteredScanlators = backupManga.excludedScanlators

        try {
            val dbManga = getManga.awaitByUrlAndSource(manga.url, manga.source)
            if (dbManga == null) {
                // Manga not in database
                restoreNewManga(manga, chapters, categories, history, tracks, backupCategories, filteredScanlators, customManga)
            } else {
                // Manga in database
                // Copy information from manga already in database
                manga.id = dbManga.id
                manga.copyFrom(dbManga)
                updateManga.await(manga.toMangaUpdate())
                // Fetch rest of manga information
                restoreExistingManga(manga, chapters, categories, history, tracks, backupCategories, filteredScanlators, customManga)
            }

            // Pull the full chapter list from the source so a restored manga is not
            // left with only the single/placeholder entry from the backup.
            runCatching {
                val source = sourceManager.get(manga.source)
                if (source != null) {
                    val fetched = source.getChapterList(manga)
                    if (fetched.isNotEmpty()) {
                        syncChaptersWithSource(fetched, manga, source)
                    }
                }
            }

            // Post-sync pass: re-apply Kotatsu read progress using the last-read anchor.
            runCatching {
                val anchor = backupManga
                val hasAnchor = anchor.kotatsuLastReadAnchorUrl != null ||
                    anchor.kotatsuLastReadAnchorName != null ||
                    anchor.kotatsuLastReadAnchorNumber > 0f ||
                    anchor.kotatsuLastReadAnchorPositionFromOldest >= 0
                if (hasAnchor) {
                    val dbChapters = getChapter.awaitAll(manga, true)
                    if (dbChapters.isNotEmpty()) {
                        var anchorChapter: Chapter? = null
                        // Number match is the most reliable handle across the two chapter lists.
                        if (anchorChapter == null && anchor.kotatsuLastReadAnchorNumber > 0f) {
                            anchorChapter = dbChapters.firstOrNull {
                                it.chapter_number > 0f && kotlin.math.abs(it.chapter_number - anchor.kotatsuLastReadAnchorNumber) < 0.001f
                            }
                        }
                        if (anchorChapter == null) {
                            val target = normalizeChapterName(anchor.kotatsuLastReadAnchorName, manga.title)
                            if (target != null) {
                                anchorChapter = dbChapters.firstOrNull { normalizeChapterName(it.name, manga.title) == target }
                                    ?: dbChapters.firstOrNull {
                                        val n = normalizeChapterName(it.name, manga.title)
                                        n != null && (n.contains(target) || target.contains(n))
                                    }
                            }
                        }
                        if (anchorChapter == null && anchor.kotatsuLastReadAnchorPositionFromOldest >= 0) {
                            val oldestFirst = dbChapters.sortedByDescending { it.source_order }
                            anchorChapter = oldestFirst.getOrNull(anchor.kotatsuLastReadAnchorPositionFromOldest)
                        }
                        if (anchorChapter == null) {
                            anchor.kotatsuLastReadAnchorUrl?.let { u ->
                                anchorChapter = dbChapters.firstOrNull { it.url == u }
                                    ?: dbChapters.firstOrNull { it.url.endsWith(u) || u.endsWith(it.url) }
                            }
                        }
                        // Last resort: chapter with the highest number <= anchor number among read candidates.
                        if (anchorChapter == null && anchor.kotatsuLastReadAnchorNumber > 0f) {
                            anchorChapter = dbChapters
                                .filter { it.chapter_number > 0f && it.chapter_number <= anchor.kotatsuLastReadAnchorNumber + 0.001f }
                                .maxByOrNull { it.chapter_number }
                        }
                        if (anchorChapter != null) {
                            val anchorOrder = anchorChapter.source_order
                            // Mark chapters at or older than the anchor as read, but keep
                            // a partially read anchor unread so the reader can resume it.
                            val anchorFullyRead = anchor.kotatsuLastReadPercent <= 0f ||
                                anchor.kotatsuLastReadPercent >= 0.99f
                            val updates = dbChapters
                                .filter { it.source_order >= anchorOrder }
                                .map { ch ->
                                    val isAnchor = ch.id == anchorChapter.id
                                    yokai.domain.chapter.models.ChapterUpdate(
                                        id = ch.id!!,
                                        read = if (isAnchor) anchorFullyRead else true,
                                        lastPageRead = if (isAnchor && anchor.kotatsuLastReadPage > 0 && !anchorFullyRead) {
                                            anchor.kotatsuLastReadPage.toLong()
                                        } else if (isAnchor && anchor.kotatsuLastReadPage > 0 && anchorFullyRead) {
                                            0L
                                        } else {
                                            null
                                        },
                                    )
                                }
                            if (updates.isNotEmpty()) {
                                updateChapter.awaitAll(updates)
                            }

                            // Show the restored read progress in Recents. Some backups
                            // carry read state but no history entry, and chapter sync can
                            // drop the restored rows together with their history.
                            val anchor = anchorChapter
                            val existingHistory = handler.awaitOneOrNull {
                                historyQueries.getByChapterUrl(anchor.url, History::mapper)
                            }
                            if (existingHistory == null) {
                                val lastReadAt = history.firstOrNull { it.lastRead > 0 }?.lastRead
                                    ?: anchor.date_upload.takeIf { it > 0 }
                                    ?: System.currentTimeMillis()
                                upsertHistory.awaitBulk(
                                    listOf(
                                        History.create(anchor).apply { last_read = lastReadAt },
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            // Reattach restored history to the fetched source chapters (by chapter
            // number when the original URL no longer exists), so Recents does not
            // keep stale/raw placeholder rows after sync.
            runCatching {
                val allDbChapters = getChapter.awaitAll(manga, true)
                val chapterNumbersByUrl = history.associate { historyEntry ->
                    historyEntry.url to chapters.firstOrNull { it.url == historyEntry.url }?.chapter_number
                }
                val historyToUpsert = mutableListOf<History>()
                for ((url, lastRead, readDuration) in history) {
                    val chapter = getChapter.awaitByUrl(url, false)
                        ?: chapterNumbersByUrl[url]?.takeIf { it > 0f }?.let { number ->
                            allDbChapters.firstOrNull { it.chapter_number == number }
                        }
                    if (chapter != null) {
                        val dbHistory = handler.awaitOneOrNull {
                            historyQueries.getByChapterUrl(chapter.url, History::mapper)
                        }
                        if (dbHistory != null) {
                            dbHistory.apply {
                                last_read = max(lastRead, dbHistory.last_read)
                                time_read = max(readDuration, dbHistory.time_read)
                            }
                            historyToUpsert.add(dbHistory)
                        } else {
                            historyToUpsert.add(
                                History.create(chapter).apply {
                                    last_read = lastRead
                                    time_read = readDuration
                                },
                            )
                        }
                    }
                }
                if (historyToUpsert.isNotEmpty()) {
                    upsertHistory.awaitBulk(historyToUpsert)
                }
            }

            runCatching { ensureRestoredHistory(manga) }
            // Persist the Kotatsu read anchor so a later chapter refresh can apply it
            // even if the source was down during this restore.
            if (backupManga.kotatsuLastReadAnchorUrl != null || backupManga.kotatsuLastReadAnchorName != null || backupManga.kotatsuLastReadAnchorNumber > 0f || backupManga.kotatsuLastReadAnchorPositionFromOldest >= 0) {
                manga.id?.let { KotatsuPendingReadAnchors.put(it, backupManga) }
            }
        } catch (e: Exception) {
            onError(manga, e)
        }

        onComplete(manga)
        LibraryUpdateJob.updateMutableFlow.tryEmit(manga.id)
    }

    /**
     * A restore can bring read chapters without any history entry, so Recents stays
     * empty. Create one entry from the newest read chapter when the manga has none.
     */
    private suspend fun ensureRestoredHistory(manga: Manga) {
        val mangaId = manga.id ?: return
        val existing = handler.awaitList {
            historyQueries.getByMangaId(mangaId, History::mapper)
        }
        if (existing.isNotEmpty()) return
        val readChapter = getChapter.awaitAll(manga, true)
            .filter { it.id != null && it.read }
            .minByOrNull { it.source_order } ?: return
        val lastReadAt = readChapter.date_upload.takeIf { it > 0 } ?: System.currentTimeMillis()
        upsertHistory.awaitBulk(
            listOf(History.create(readChapter).apply { last_read = lastReadAt }),
        )
    }

    /**
     * Fetches manga information
     *
     * @param manga manga that needs updating
     * @param chapters chapters of manga that needs updating
     * @param categories categories that need updating
     */
    private suspend fun restoreNewManga(
        manga: Manga,
        chapters: List<Chapter>,
        categories: List<Int>,
        history: List<BackupHistory>,
        tracks: List<Track>,
        backupCategories: List<BackupCategory>,
        filteredScanlators: List<String>,
        customManga: CustomMangaInfo?,
    ) {
        val fetchedManga = manga.also {
            it.initialized = it.description != null
            it.id = insertManga.await(it)
        }
        fetchedManga.id ?: return

        restoreChapters(fetchedManga, chapters)
        restoreExtras(fetchedManga, categories, history, tracks, backupCategories, filteredScanlators, customManga)
    }

    private suspend fun restoreExistingManga(
        backupManga: Manga,
        chapters: List<Chapter>,
        categories: List<Int>,
        history: List<BackupHistory>,
        tracks: List<Track>,
        backupCategories: List<BackupCategory>,
        filteredScanlators: List<String>,
        customManga: CustomMangaInfo?,
    ) {
        restoreChapters(backupManga, chapters)
        restoreExtras(backupManga, categories, history, tracks, backupCategories, filteredScanlators, customManga)
    }

    private suspend fun restoreChapters(manga: Manga, chapters: List<Chapter>) {
        val dbChapters = getChapter.awaitAll(manga, true)

        chapters.forEach { chapter ->
            val dbChapter = dbChapters.find { it.url == chapter.url }
            if (dbChapter != null) {
                chapter.id = dbChapter.id
                chapter.copyFrom(dbChapter as SChapter)
                if (dbChapter.read && !chapter.read) {
                    chapter.read = dbChapter.read
                    chapter.last_page_read = dbChapter.last_page_read
                } else if (chapter.last_page_read == 0 && dbChapter.last_page_read != 0) {
                    chapter.last_page_read = dbChapter.last_page_read
                }
                if (!chapter.bookmark && dbChapter.bookmark) {
                    chapter.bookmark = dbChapter.bookmark
                }
            }

            chapter.manga_id = manga.id
        }

        val newChapters = chapters.groupBy { it.id != null }
        newChapters[true]?.let { updateChapter.awaitAll(it.map(Chapter::toProgressUpdate)) }
        newChapters[false]?.let { insertChapter.awaitBulk(it) }
    }

    private suspend fun restoreExtras(
        manga: Manga,
        categories: List<Int>,
        history: List<BackupHistory>,
        tracks: List<Track>,
        backupCategories: List<BackupCategory>,
        filteredScanlators: List<String>,
        customManga: CustomMangaInfo?,
    ) {
        restoreCategories(manga, categories, backupCategories)
        restoreHistoryForManga(history)
        restoreTrackForManga(manga, tracks)
        restoreFilteredScanlatorsForManga(manga, filteredScanlators)
        customManga?.let {
            it.mangaId = manga.id!!
            launchNow {
                customMangaManager.saveMangaInfo(it)
            }
        }
    }

    /**
     * Restores the categories a manga is in.
     *
     * @param manga the manga whose categories have to be restored.
     * @param categories the categories to restore.
     */
    private suspend fun restoreCategories(manga: Manga, categories: List<Int>, backupCategories: List<BackupCategory>) {
        val dbCategories = getCategories.await()
        val mangaCategoriesToUpdate = ArrayList<MangaCategory>(categories.size)
        categories.forEach { backupCategoryOrder ->
            backupCategories.firstOrNull {
                it.order == backupCategoryOrder
            }?.let { backupCategory ->
                dbCategories.firstOrNull { dbCategory ->
                    dbCategory.name == backupCategory.name
                }?.let { dbCategory ->
                    mangaCategoriesToUpdate += MangaCategory.create(manga, dbCategory)
                }
            }
        }

        // Update database
        if (mangaCategoriesToUpdate.isNotEmpty()) {
            setMangaCategories.awaitAll(listOf(manga.id!!), mangaCategoriesToUpdate)
        }
    }

    /**
     * Restore history from Json
     *
     * @param history list containing history to be restored
     */
    internal suspend fun restoreHistoryForManga(history: List<BackupHistory>) {
        // List containing history to be updated
        val historyToBeUpdated = ArrayList<History>(history.size)
        for ((url, lastRead, readDuration) in history) {
            val dbHistory = handler.awaitOneOrNull { historyQueries.getByChapterUrl(url, History::mapper) }
            // Check if history already in database and update
            if (dbHistory != null) {
                dbHistory.apply {
                    last_read = max(lastRead, dbHistory.last_read)
                    time_read = max(readDuration, dbHistory.time_read)
                }
                historyToBeUpdated.add(dbHistory)
            } else {
                // If not in database create
                getChapter.awaitByUrl(url, false)?.let {
                    val historyToAdd = History.create(it).apply {
                        last_read = lastRead
                        time_read = readDuration
                    }
                    historyToBeUpdated.add(historyToAdd)
                }
            }
        }
        upsertHistory.awaitBulk(historyToBeUpdated)
    }

    /**
     * Restores the sync of a manga.
     *
     * @param manga the manga whose sync have to be restored.
     * @param tracks the track list to restore.
     */
    private suspend fun restoreTrackForManga(manga: Manga, tracks: List<Track>) {
        // Fix foreign keys with the current manga id
        tracks.map { it.manga_id = manga.id!! }

        // Get tracks from database
        val dbTracks = getTrack.awaitAllByMangaId(manga.id!!)
        val trackToUpdate = mutableListOf<Track>()

        tracks.forEach { track ->
            var isInDatabase = false
            for (dbTrack in dbTracks) {
                if (track.sync_id == dbTrack.sync_id) {
                    // The sync is already in the db, only update its fields
                    if (track.media_id != dbTrack.media_id) {
                        dbTrack.media_id = track.media_id
                    }
                    if (track.library_id != dbTrack.library_id) {
                        dbTrack.library_id = track.library_id
                    }
                    dbTrack.last_chapter_read = max(dbTrack.last_chapter_read, track.last_chapter_read)
                    isInDatabase = true
                    trackToUpdate.add(dbTrack)
                    break
                }
            }
            if (!isInDatabase) {
                // Insert new sync. Let the db assign the id
                track.id = null
                trackToUpdate.add(track)
            }
        }
        // Update database
        if (trackToUpdate.isNotEmpty()) {
            insertTrack.awaitBulk(trackToUpdate)
        }
    }

    private fun normalizeChapterName(name: String?, mangaTitle: String): String? {
        if (name.isNullOrBlank()) return null
        var result = name.lowercase()
        if (mangaTitle.isNotBlank()) result = result.replace(mangaTitle.lowercase(), "")
        result = result.replace(Regex("[^a-z0-9]"), "")
        return result.takeIf { it.isNotBlank() }
    }

    private suspend fun restoreFilteredScanlatorsForManga(manga: Manga, filteredScanlators: List<String>) {
        val currentExcluded = manga.id?.let { getExcludedScanlators.await(it) }.orEmpty()
        val actualList = currentExcluded + filteredScanlators
        MangaUtil.setScanlatorFilter(manga, actualList.toSet())
    }
}
