package yokai.core.migration.migrations

import android.app.Application
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import co.touchlab.kermit.Logger
import kotlin.math.abs
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.migration.Migration
import yokai.core.migration.MigrationContext
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.manga.interactor.GetLibraryManga
import eu.kanade.tachiyomi.util.chapter.ChapterFetchDates

class UpdatesDayRepairMigration : Migration {

    override val version: Float = 192f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val context = migrationContext.get<Application>() ?: return false
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.getBoolean(KEY_DONE, false)) return true

        val now = System.currentTimeMillis()
        val getLibraryManga = Injekt.get<GetLibraryManga>() ?: return false
        val getChapter = Injekt.get<GetChapter>() ?: return false
        val updateChapter = Injekt.get<UpdateChapter>() ?: return false

        val windowDays = ChapterFetchDates.INITIAL_IMPORT_UPDATES_WINDOW_DAYS
        val windowMs = windowDays.toLong() * ChapterFetchDates.DAY_MS

        // Collect every favourite's chapter together with its manga.
        val all = mutableListOf<Pair<eu.kanade.tachiyomi.domain.manga.models.Manga, eu.kanade.tachiyomi.data.database.models.Chapter>>()
        val dayCounts = linkedMapOf<Long, Int>()
        getLibraryManga.await().forEach { item ->
            val manga = item.manga
            runCatching {
                getChapter.awaitAll(manga, false).forEach { chapter ->
                    all += manga to chapter
                    if (chapter.date_upload > 0L) {
                        val day = ChapterFetchDates.midnight(chapter.date_fetch)
                        dayCounts[day] = (dayCounts[day] ?: 0) + 1
                    }
                }
            }
        }

        // The two clustered restore days are the days with the most chapters.
        val clusteredDays = dayCounts.entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
            .filter { (dayCounts[it] ?: 0) >= CLUSTER_THRESHOLD }

        if (clusteredDays.isEmpty()) {
            prefs.edit { putBoolean(KEY_DONE, true) }
            return true
        }

        var changed = 0
        all.groupBy { ChapterFetchDates.midnight(it.second.date_fetch) }.forEach { (day, items) ->
            if (day !in clusteredDays) return@forEach
            val updates = mutableListOf<ChapterUpdate>()
            items.forEach { (manga, chapter) ->
                val chapterId = chapter.id ?: return@forEach
                val dateAdded = manga.date_added
                val newFetch = if (!chapter.read && chapter.date_upload > 0L &&
                    now - chapter.date_upload in 0L..windowMs
                ) {
                    ChapterFetchDates.clamp(chapter.date_upload, dateAdded + 1, now)
                } else {
                    if (dateAdded > 0L) dateAdded - 1 else 0L
                }
                if (newFetch != chapter.date_fetch) {
                    updates += ChapterUpdate(id = chapterId, dateFetch = newFetch)
                    changed++
                }
            }
            if (updates.isNotEmpty()) {
                runCatching { updateChapter.awaitAll(updates) }
                    .onFailure { Logger.e(it) { "UpdatesDayRepair: update failed" } }
            }
        }

        prefs.edit { putBoolean(KEY_DONE, true) }
        Logger.i { "UpdatesDayRepair: changed=$changed clusteredDays=$clusteredDays" }
        return true
    }

    private companion object {
        const val KEY_DONE = "updates_day_repair_done"
        const val CLUSTER_THRESHOLD = 10
    }
}
