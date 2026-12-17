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
import eu.kanade.tachiyomi.util.system.rethrowIfCancellation
import kotlinx.coroutines.CancellationException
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

            // Persist the Kotatsu read anchor so a later chapter refresh can apply it
            // even if the source was down during this restore. Register before fetching
            // so syncChaptersWithSource can apply and remove it on success.
            val hasAnchor = backupManga.kotatsuLastReadAt > 0L ||
                backupManga.kotatsuLastReadAnchorChapterId != 0L ||
                backupManga.kotatsuLastReadAnchorUrl != null ||
                backupManga.kotatsuLastReadAnchorName != null ||
                backupManga.kotatsuLastReadAnchorNumber > 0f ||
                backupManga.kotatsuLastReadAnchorPositionFromOldest >= 0 ||
                backupManga.kotatsuLastReadPercent > 0f
            if (hasAnchor) {
                manga.id?.let { KotatsuPendingReadAnchors.put(it, backupManga) }
            }

            // Only fetch the full chapter list from the source when the backup did not
            // already carry chapters. Backups normally include the full chapter list,
            // so fetching again for every restored title makes large imports very slow.
            if (chapters.isEmpty()) {
                runCatching {
                    val source = sourceManager.get(manga.source)
                    if (source != null) {
                        val fetched = source.getChapterList(manga)
                        if (fetched.isNotEmpty()) {
                            // Restore is a first import: these chapters are not updates.
                            syncChaptersWithSource(fetched, manga, source, isInitialImport = true)
                        }
                    }
                }
            }
            // If an anchor is still pending (source down / chapters not loaded), record it.
            if (hasAnchor && manga.id != null &&
                eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.get(manga.id!!) != null
            ) {
                eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.recordPending(
                    manga.id!!, manga.title, "source down or chapters not loaded",
                )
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
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            onError(manga, e)
            return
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

        // Match a first import: keep all but the newest chapter old so restored
        // manga does not flood Updates, but let the newest chapter line up in
        // Updates so Kotatsu feeds show up there like Tachiyomi J2K.
        val sortedBySourceOrder = chapters.sortedBy { it.source_order }
        val newestUrl = sortedBySourceOrder.firstOrNull()?.url
        val now = System.currentTimeMillis()
        val dateAdded = manga.date_added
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
            } else {
                // Newly inserted chapter: assign a fetch date so it shows up in
                // Updates instead of keeping a stale backup timestamp.
                chapter.date_fetch = if (chapter.url == newestUrl) {
                    now
                } else {
                    if (dateAdded > 0L) dateAdded - 1 else 0L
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
            it.mangaId = manga.id ?: return@let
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
            val mangaId = manga.id ?: return
            setMangaCategories.awaitAll(listOf(mangaId), mangaCategoriesToUpdate)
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
        val mangaId = manga.id ?: return
        tracks.map { it.manga_id = mangaId }

        // Get tracks from database
        val dbTracks = getTrack.awaitAllByMangaId(mangaId)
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
