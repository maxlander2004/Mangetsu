package eu.kanade.tachiyomi.util.chapter

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.encodeMemo
import eu.kanade.tachiyomi.source.model.safeMemo
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.*
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.data.DatabaseHandler
import yokai.domain.chapter.interactor.DeleteChapter
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.InsertChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.chapter.services.ChapterRecognition
import yokai.domain.library.LibraryPreferences
import yokai.domain.manga.interactor.GetExcludedScanlators
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate

/**
 * Result of a chapter sync with the source.
 *
 * @param added chapters newly inserted.
 * @param removed chapters deleted.
 * @param wasInitialImport true when this sync was a first import (restore or
 *   empty library) and the chapters must not count as "new".
 */
data class SyncResult(
    val added: List<Chapter>,
    val removed: List<Chapter>,
    val wasInitialImport: Boolean,
)

/**
 * Helper method for syncing the list of chapters from the source with the ones from the database.
 *
 * @param db the database.
 * @param rawSourceChapters a list of chapters from the source.
 * @param manga the manga of the chapters.
 * @param source the source of the chapters.
 * @return a pair of new insertions and deletions.
 */
suspend fun syncChaptersWithSource(
    rawSourceChapters: List<SChapter>,
    manga: Manga,
    source: Source,
    deleteChapter: DeleteChapter = Injekt.get(),
    getChapter: GetChapter = Injekt.get(),
    insertChapter: InsertChapter = Injekt.get(),
    updateChapter: UpdateChapter = Injekt.get(),
    updateManga: UpdateManga = Injekt.get(),
    handler: DatabaseHandler = Injekt.get(),
    libraryPreferences: LibraryPreferences = Injekt.get(),
    getExcludedScanlators: GetExcludedScanlators = Injekt.get(),
    // True for a restore or another first import: the chapters are not "new",
    // so they must not appear in Updates.
    isInitialImport: Boolean = false,
): SyncResult {
    if (rawSourceChapters.isEmpty()) {
        throw Exception("No chapters found")
    }

    val downloadManager: DownloadManager by injectLazy()
    // Chapters from db.
    val dbChapters = getChapter.awaitAll(manga, false)

    val sourceChapters = rawSourceChapters
        .distinctBy { it.url }
        .mapIndexed { i, sChapter ->
            Chapter.create().apply {
                copyFrom(sChapter)
                name = with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) }
                manga_id = manga.id
                source_order = i
            }
        }

    // Chapters from the source not in db.
    val toAdd = mutableListOf<Chapter>()

    // Chapters whose metadata have changed.
    val toChange = mutableListOf<ChapterUpdate>()

    val duplicates = dbChapters.groupBy { it.url }
        .filter { it.value.size > 1 }
        .flatMap { (_, chapters) ->
            chapters.drop(1)
        }
    val notInSource = dbChapters.filterNot { dbChapter ->
        sourceChapters.any { sourceChapter ->
            dbChapter.url == sourceChapter.url
        }
    }
    val toDelete = duplicates + notInSource

    val managedUrls = mutableListOf<String>()

    for (sourceChapter in sourceChapters) {
        val chapter = sourceChapter

        if (chapter.url in managedUrls) continue

        if (source is HttpSource) {
            source.prepareNewChapter(chapter, manga)
        }
        chapter.chapter_number = ChapterRecognition.parseChapterNumber(chapter.name, manga.title, chapter.chapter_number)

        val dbChapter = dbChapters.find { it.url == chapter.url }

        // Add the chapter if not in db already, or update if the metadata changed.
        if (dbChapter == null) {
            toAdd.add(chapter)
        } else {
            if (shouldUpdateDbChapter(dbChapter, chapter)) {
                if ((dbChapter.name != chapter.name || dbChapter.scanlator != chapter.scanlator) &&
                    downloadManager.isChapterDownloaded(dbChapter, manga)
                ) {
                    downloadManager.renameChapter(source, manga, dbChapter, chapter)
                }
                val update = ChapterUpdate(
                    dbChapter.id!!,
                    scanlator = chapter.scanlator,
                    name = chapter.name,
                    dateUpload = chapter.date_upload,
                    chapterNumber = chapter.chapter_number.toDouble(),
                    sourceOrder = chapter.source_order.toLong(),
                    memo = chapter.safeMemo().encodeMemo(),
                )
                toChange.add(update)
            }
        }

        managedUrls.add(chapter.url)
    }

    // Return if there's nothing to add, delete or change, avoid unnecessary db transactions.
    if (toAdd.isEmpty() && toDelete.isEmpty() && toChange.isEmpty()) {
        // TODO: Predict when the next chapter gonna release
        return SyncResult(emptyList(), emptyList(), false)
    }

    val changedOrDuplicateReadUrls = mutableSetOf<String>()

    val deletedChapterNumbers = TreeSet<Float>()
    val deletedReadChapterNumbers = TreeSet<Float>()
    val deletedBookmarkedChapterNumbers = TreeSet<Float>()

    val readChapterNumbers = dbChapters
        .asSequence()
        .filter { it.read && it.isRecognizedNumber }
        .map { it.chapter_number }
        .toSet()

    val maxReadChapterNumber = dbChapters
        .asSequence()
        .filter { it.read && it.isRecognizedNumber }
        .map { it.chapter_number }
        .maxOrNull()

    toDelete.forEach {
        if (it.read) deletedReadChapterNumbers.add(it.chapter_number)
        if (it.bookmark) deletedBookmarkedChapterNumbers.add(it.chapter_number)
        deletedChapterNumbers.add(it.chapter_number)
    }

    // Transfer read/bookmark progress from restored (unmatched) chapters onto newly
    // fetched source chapters that share the same chapter number or name, so a
    // Kotatsu restore does not lose its read state after the full list is fetched.
    val matchedDbChapterIds = mutableSetOf<Long>()
    for (chapter in toAdd) {
        val dbChapter = dbChapters.firstOrNull { db ->
            db.id !in matchedDbChapterIds &&
                db.read &&
                (
                    (chapter.chapter_number > 0f && db.chapter_number == chapter.chapter_number) ||
                        (chapter.name.isNotBlank() && db.name == chapter.name) ||
                        (chapter.name.isNotBlank() && db.name.isNotBlank() &&
                            normalizeName(chapter.name) == normalizeName(db.name))
                )
        }
        if (dbChapter != null) {
            chapter.read = true
            if (dbChapter.bookmark) chapter.bookmark = true
            if (chapter.last_page_read == 0) chapter.last_page_read = dbChapter.last_page_read
            matchedDbChapterIds.add(dbChapter.id!!)
        } else if (
            maxReadChapterNumber != null &&
            chapter.isRecognizedNumber &&
            chapter.chapter_number > 0f &&
            chapter.chapter_number <= maxReadChapterNumber
        ) {
            // Fallback: keep chapters up to the last read one marked as read.
            chapter.read = true
        }
    }

    val now = Date().time

    val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
        .contains(LibraryPreferences.MARK_DUPLICATE_READ_CHAPTER_READ_NEW)

    // A first import (restore, or a title that had no chapters yet) must not look
    // like a batch of new chapters in Updates. Keep those chapters older than the
    // date the title entered the library, and keep their relative order.
    // A pending Kotatsu anchor means the title was restored but not synced yet, so
    // the first sync after a restore counts as an import too.
    val pendingAnchor = manga.id?.let {
        eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.get(it)
    }
    // Guard against treating an old title that simply had zero chapters (e.g. a
    // fetch that failed long ago) as an initial import: only dbChapters.isEmpty()
    // counts as an import when the title was added/restored within the last 30
    // days, or when a pending Kotatsu anchor exists. Otherwise the chapters are
    // real new chapters.
    val initialImport = ChapterImportPolicy.isInitialImport(
        isInitialImport = isInitialImport,
        dbEmpty = dbChapters.isEmpty(),
        pendingAnchor = pendingAnchor != null,
        dateAdded = manga.date_added,
        now = now,
    )
    val dateAdded = manga.date_added
    val initialFetchBase = ChapterFetchDates.initialBase(now, dateAdded)

    // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
    // Sources MUST return the chapters from most to less recent, which is common.
    var itemCount = toAdd.size
    // On a first import (restore / empty library) most chapters are treated as
    // old so they do not flood Updates. But the newest chapter of each manga
    // (the first one returned by the source) must line up in Updates, so it keeps
    // a "new" fetch date. Sources return chapters from most to less recent.
    var updatedToAdd = toAdd.mapIndexed { index, toAddItem ->
        val chapter: Chapter = toAddItem.copy()

        // On a first import, chapters the user has already read (or all but the
        // newest when there is no read progress) stay old so they do not flood
        // Updates. Chapters newer than the last read one keep a "new" fetch date
        // so they line up in Updates.
        val importedOld = initialImport && index > 0 &&
            (maxReadChapterNumber == null || chapter.chapter_number <= maxReadChapterNumber)
        chapter.date_fetch = if (importedOld) {
            ChapterFetchDates.initialFetch(initialFetchBase, itemCount)
        } else {
            now + itemCount
        }
        itemCount--

        // When a refresh replaces a chapter (changed URL, relinked source,
        // restored Kotatsu title, Cloudflare URL change), keep the fetch date
        // of the old chapter with the same number or URL instead of stamping
        // it with today. Such a replacement is not a new chapter.
        val replacedOldDate = ChapterReplacementDates.preservedDateFetch(
            chapter.chapter_number,
            chapter.url,
            chapter.name,
            toDelete.map { old ->
                ChapterReplacementDates.DeletedChapter(
                    chapterNumber = old.chapter_number,
                    url = old.url,
                    name = old.name,
                    dateFetch = old.date_fetch,
                )
            },
        )
        if (replacedOldDate != null) {
            chapter.date_fetch = replacedOldDate
            changedOrDuplicateReadUrls.add(chapter.url)
        }

        if (chapter.chapter_number in readChapterNumbers && markDuplicateAsRead) {
            changedOrDuplicateReadUrls.add(chapter.url)
            chapter.read = true
        }

        if (!chapter.read && maxReadChapterNumber != null &&
            chapter.isRecognizedNumber && chapter.chapter_number > 0f &&
            chapter.chapter_number <= maxReadChapterNumber
        ) {
            chapter.read = true
        }

        if (!chapter.isRecognizedNumber || chapter.chapter_number !in deletedChapterNumbers) return@mapIndexed chapter

        chapter.read = chapter.chapter_number in deletedReadChapterNumbers
        chapter.bookmark = chapter.chapter_number in deletedBookmarkedChapterNumbers

        // Try to use the fetch date it originally had to not pollute 'Updates' tab
        toDelete.filter { it.chapter_number == chapter.chapter_number }
            .minByOrNull { it.date_fetch }?.let {
                chapter.date_fetch = it.date_fetch
            }

        changedOrDuplicateReadUrls.add(chapter.url)

        chapter
    }

    // Keep history across chapter replacement. When a fetched list no longer has the
    // old chapter URLs (typical after a Kotatsu restore), the old chapters are deleted
    // and the foreign key cascade removes their history. Copy that history onto the
    // replacement chapter with the same number before it is lost.
    val deletedChapterIds = toDelete.mapNotNull { it.id }
    val historyRows = handler.awaitList {
        historyQueries.getByMangaId(manga.id!!, History::mapper)
    }
    val historyByDeletedChapterId = historyRows
        .filter { it.chapter_id in deletedChapterIds }
        .associateBy { it.chapter_id }
    val chaptersWithHistory = historyRows.map { it.chapter_id }.toSet()

    handler.await(inTransaction = true) {
        if (toDelete.isNotEmpty()) {
            val idsToDelete = toDelete.mapNotNull { it.id }
            deleteChapter.awaitAllById(idsToDelete)
        }

        if (updatedToAdd.isNotEmpty()) {
            updatedToAdd = insertChapter.awaitBulk(updatedToAdd)
        }

        if (toChange.isNotEmpty()) {
            updateChapter.awaitAll(toChange)
        }

        if (historyByDeletedChapterId.isNotEmpty()) {
            val newChaptersByNumber = updatedToAdd
                .filter { it.id != null && it.chapter_number > 0f }
                .groupBy { it.chapter_number }
            historyByDeletedChapterId.forEach { (oldChapterId, history) ->
                val oldChapter = toDelete.firstOrNull { it.id == oldChapterId } ?: return@forEach
                val newChapter = if (oldChapter.chapter_number > 0f) {
                    newChaptersByNumber[oldChapter.chapter_number]?.firstOrNull()
                } else {
                    null
                } ?: updatedToAdd.firstOrNull {
                    it.id != null && it.name.isNotBlank() && it.name == oldChapter.name
                } ?: return@forEach
                val newChapterId = newChapter.id ?: return@forEach
                if (newChapterId in chaptersWithHistory) return@forEach
                historyQueries.upsert(newChapterId, history.last_read, history.time_read)
            }
        }

        // Fix order in source.
        sourceChapters.forEach { chapter ->
            if (chapter.manga_id == null) return@forEach
            chaptersQueries.fixSourceOrder(
                url = chapter.url,
                mangaId = chapter.manga_id!!,
                sourceOrder = chapter.source_order.toLong(),
            )
        }

        // TODO: Predict when the next chapter gonna release

        // Set this manga as updated since chapters were changed
        // Note that last_update actually represents last time the chapter list changed at all
        // Those changes already checked beforehand, so we can proceed to updating the manga
        manga.last_update = Date().time
        updateManga.await(MangaUpdate(manga.id!!, lastUpdate = manga.last_update))
    }

    // Apply any pending Kotatsu read anchor for this manga now that the live chapter
    // list has been stored. On success the anchor is removed; on failure it stays
    // pending and is retried on the next refresh.
    val mangaId = manga.id
    if (mangaId != null) {
        val pending = pendingAnchor
        // Clean up stale pending entries for manga that no longer exist, once.
        eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.cleanupStaleIfNeeded()
        if (pending != null) {
            try {
                val liveChapters = sourceChapters.map { sc ->
                    eu.kanade.tachiyomi.data.backup.restore.kotatsu.LiveChapter(
                        url = sc.url,
                        name = sc.name,
                        number = sc.chapter_number,
                        uploadDate = sc.date_upload,
                        sourceOrder = sc.source_order,
                        kotatsuId = (source as? eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource)?.kotatsuChapterId(manga.url, sc.url),
                    )
                }
                val anchorInput = eu.kanade.tachiyomi.data.backup.restore.kotatsu.ReadAnchorInput(
                    chapterId = pending.kotatsuLastReadAnchorChapterId.takeIf { it != 0L },
                    page = pending.kotatsuLastReadPage,
                    percent = pending.kotatsuLastReadPercent,
                    chaptersCount = pending.chaptersCount.takeIf { it > 0 },
                    indexPosition = pending.kotatsuLastReadAnchorPositionFromOldest.takeIf { it >= 0 },
                    name = pending.kotatsuLastReadAnchorName,
                    number = pending.kotatsuLastReadAnchorNumber.takeIf { it > 0f },
                    url = pending.kotatsuLastReadAnchorUrl,
                )
                when (val result = eu.kanade.tachiyomi.data.backup.restore.kotatsu.ReadAnchorResolver.resolve(anchorInput, liveChapters)) {
                    is eu.kanade.tachiyomi.data.backup.restore.kotatsu.ReadAnchorResult.Resolved -> {
                        co.touchlab.kermit.Logger.d { "KotatsuRestore: manga=${manga.id} strategy=${result.resolution.strategy} anchor=${result.resolution.anchorChapter.url}" }
                        val res = result.resolution
                        val dbChaptersNow = getChapter.awaitAll(manga, true)
                        val toMark = res.idsToMarkRead.toSet()
                        val updates = dbChaptersNow.mapNotNull { ch ->
                            if (ch.id == null) return@mapNotNull null
                            val isAnchor = ch.url == res.anchorChapter.url
                            val shouldMarkRead = toMark.contains(ch.url) || (isAnchor && res.anchorIsFinished)
                            // Never write read = false; never overwrite an already read
                            // chapter. Only touch chapters that are not read yet.
                            if (ch.read) {
                                // For an unread anchor that the user has not finished,
                                // only set the page when none is stored yet.
                                if (isAnchor && !res.anchorIsFinished && pending.kotatsuLastReadPage > 0 && ch.last_page_read == 0) {
                                    return@mapNotNull yokai.domain.chapter.models.ChapterUpdate(
                                        id = ch.id!!,
                                        lastPageRead = pending.kotatsuLastReadPage.toLong(),
                                    )
                                }
                                return@mapNotNull null
                            }
                            if (!shouldMarkRead && !(isAnchor && !res.anchorIsFinished)) return@mapNotNull null
                            yokai.domain.chapter.models.ChapterUpdate(
                                id = ch.id!!,
                                read = if (shouldMarkRead) true else null,
                                lastPageRead = if (isAnchor && !res.anchorIsFinished && pending.kotatsuLastReadPage > 0 && ch.last_page_read == 0) {
                                    pending.kotatsuLastReadPage.toLong()
                                } else {
                                    null
                                },
                            )
                        }
                        if (updates.isNotEmpty()) {
                            updateChapter.awaitAll(updates)
                        }
                        // Write history row for the anchor chapter.
                        val anchorDb = dbChaptersNow.firstOrNull { it.url == res.anchorChapter.url }
                        if (anchorDb != null) {
                            val existing = handler.awaitOneOrNull {
                                historyQueries.getByChapterUrl(anchorDb.url, History::mapper)
                            }
                            if (existing == null) {
                                val lastReadAt = pending.kotatsuLastReadAt.takeIf { it > 0 }
                                    ?: pending.historyLastRead.takeIf { it > 0 }
                                    ?: anchorDb.date_upload.takeIf { it > 0 }
                                    ?: System.currentTimeMillis()
                                handler.await { historyQueries.upsert(anchorDb.id!!, lastReadAt, 0L) }
                            }
                        }
                        eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.remove(mangaId)
                        eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.recordResolved(
                            mangaId = mangaId,
                            title = manga.title,
                            strategy = res.strategy,
                            approximate = res.approximate,
                            backupChapterId = pending.kotatsuLastReadAnchorChapterId,
                            liveChapterIds = liveChapters.mapNotNull { it.kotatsuId }.take(5),
                        )
                    }
                    is eu.kanade.tachiyomi.data.backup.restore.kotatsu.ReadAnchorResult.Failed -> {
                        co.touchlab.kermit.Logger.d { "KotatsuRestore: manga=${manga.id} FAILED ${result.reason}" }
                        val updated = pending.copy(
                            attempts = pending.attempts + 1,
                            lastFailureReason = result.reason,
                        )
                        eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.recordFailed(mangaId, manga.title, result.reason)
                        if (updated.attempts >= 5) {
                            eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.remove(mangaId)
                            co.touchlab.kermit.Logger.w { "KotatsuRestore: manga=${manga.id} removed pending after ${updated.attempts} failures: ${result.reason}" }
                        } else {
                            eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.put(updated)
                        }
                    }
                }
            } catch (e: Exception) {
                val updated = pending.copy(
                    attempts = pending.attempts + 1,
                    lastFailureReason = e.message,
                )
                eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuRestoreReport.recordFailed(mangaId, manga.title, e.message)
                if (updated.attempts >= 5) {
                    eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.remove(mangaId)
                } else {
                    eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuPendingReadAnchors.put(updated)
                }
            }
        }
    }

    val filteredScanlators = manga.id?.let { getExcludedScanlators.await(it) }.orEmpty()

    Logger.d {
        "ChapterSync manga=${manga.id} date_added=${manga.date_added} wasInitialImport=$initialImport " +
            "added=${updatedToAdd.size} removed=${toDelete.size} " +
            updatedToAdd.take(3).joinToString("; ") { "fetch=${it.date_fetch} upload=${it.date_upload}" }
    }

    return SyncResult(
        added = updatedToAdd.filterNot {
            it.url in changedOrDuplicateReadUrls || it.scanlator in filteredScanlators
        },
        removed = toDelete.filterNot { it.url in changedOrDuplicateReadUrls },
        wasInitialImport = initialImport,
    )
}

/**
 * The fetch date a first import gives its chapters. They must be older than the
 * date the title entered the library, so they never show up in Updates.
 */
object ChapterFetchDates {
    fun initialBase(now: Long, dateAdded: Long): Long = if (dateAdded in 1..now) dateAdded else now

    /** Every value stays below [base], and stays unique so the order is stable. */
    fun initialFetch(base: Long, remaining: Int): Long = base - remaining
}

private fun normalizeName(name: String): String =
    name.lowercase().replace(Regex("[^a-z0-9]"), "")

// checks if the chapter in db needs updated
private fun shouldUpdateDbChapter(dbChapter: Chapter, sourceChapter: Chapter): Boolean {
    return dbChapter.scanlator != sourceChapter.scanlator ||
        dbChapter.name != sourceChapter.name ||
        dbChapter.date_upload != sourceChapter.date_upload ||
        dbChapter.chapter_number != sourceChapter.chapter_number ||
        dbChapter.source_order != sourceChapter.source_order ||
        dbChapter.safeMemo() != sourceChapter.safeMemo()
}
