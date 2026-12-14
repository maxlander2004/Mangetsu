package yokai.core.migration.migrations

import android.app.Application
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import co.touchlab.kermit.Logger
import kotlin.math.min
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.migration.Migration
import yokai.core.migration.MigrationContext
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.history.HistoryRepository
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate

/** The date rules of the repair, kept pure so they can be tested. */
object KotatsuDateRepair {
    const val DAY_MS = 24L * 60L * 60L * 1000L

    /** A date more than one day in the future cannot come from a real backup. */
    fun isFuture(value: Long, now: Long): Boolean = value > now + DAY_MS

    /**
     * Older builds multiplied the Kotatsu millisecond date by 1000, so divide it
     * back. Keep a sane value as is, and fall back to now when the result makes
     * no sense.
     */
    fun fixedDateAdded(value: Long, now: Long): Long {
        val divided = value / 1000L
        return if (divided >= 1L && !isFuture(divided, now)) divided else now
    }

    /** Chapters that exist now must not look newer than the title in the library. */
    fun fixedDateFetch(dateFetch: Long, dateAdded: Long): Long = min(dateFetch, dateAdded)

    fun fixedLastRead(value: Long, now: Long): Long = fixedDateAdded(value, now)
}

/**
 * One-time repair for libraries restored from a Kotatsu backup by a build that
 * multiplied the millisecond dates by 1000. It fixes the "Date added" values,
 * stops the old chapters from flooding Updates, and repairs the history times.
 */
class KotatsuDateRepairMigration : Migration {

    override val version: Float = 182f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val context = migrationContext.get<Application>() ?: return false
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.getBoolean(KEY_DONE, false)) return true

        val now = System.currentTimeMillis()
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val updateManga = Injekt.get<UpdateManga>()
        val getChapter = Injekt.get<GetChapter>()
        val updateChapter = Injekt.get<UpdateChapter>()
        val historyRepository = Injekt.get<HistoryRepository>()

        var repairedManga = 0
        var repairedChapters = 0
        var repairedHistory = 0

        getLibraryManga.await().forEach { item ->
            val manga = item.manga
            val mangaId = manga.id ?: return@forEach
            if (!KotatsuDateRepair.isFuture(manga.date_added, now)) return@forEach

            val fixedAdded = KotatsuDateRepair.fixedDateAdded(manga.date_added, now)
            updateManga.await(MangaUpdate(id = mangaId, dateAdded = fixedAdded))
            repairedManga++

            runCatching {
                val chapters = getChapter.awaitAll(manga, false)
                val updates = chapters.mapNotNull { chapter ->
                    val chapterId = chapter.id ?: return@mapNotNull null
                    val fixedFetch = KotatsuDateRepair.fixedDateFetch(chapter.date_fetch, fixedAdded)
                    if (fixedFetch == chapter.date_fetch) {
                        null
                    } else {
                        ChapterUpdate(id = chapterId, dateFetch = fixedFetch)
                    }
                }
                if (updates.isNotEmpty()) {
                    updateChapter.awaitAll(updates)
                    repairedChapters += updates.size
                }
            }.onFailure { Logger.e(it) { "KotatsuDateRepair: chapters of $mangaId" } }

            runCatching {
                historyRepository.getAllByMangaId(mangaId).forEach { row ->
                    if (!KotatsuDateRepair.isFuture(row.last_read, now)) return@forEach
                    historyRepository.upsert(
                        chapterId = row.chapter_id,
                        lastRead = KotatsuDateRepair.fixedLastRead(row.last_read, now),
                        timeRead = 0L,
                    )
                    repairedHistory++
                }
            }.onFailure { Logger.e(it) { "KotatsuDateRepair: history of $mangaId" } }
        }

        prefs.edit { putBoolean(KEY_DONE, true) }
        Logger.i {
            "KotatsuDateRepair: manga=$repairedManga chapters=$repairedChapters history=$repairedHistory"
        }
        return true
    }

    private companion object {
        const val KEY_DONE = "kotatsu_date_repair_done"
    }
}
