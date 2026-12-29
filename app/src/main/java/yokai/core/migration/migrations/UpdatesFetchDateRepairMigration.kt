package yokai.core.migration.migrations

import android.app.Application
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import co.touchlab.kermit.Logger
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.migration.Migration
import yokai.core.migration.MigrationContext
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.models.Manga

/**
 * Past builds stamped chapters that had no fetch date with the title's date_added (or now),
 * which made every chapter of an imported manga look like a "today" update. That hid the real
 * past update days behind pages of today rows.
 *
 * This migration undoes that: a chapter whose fetch date sits in the import window
 * (date_added - 60s .. date_added) is an imported chapter, not a real update, so its fetch
 * date goes back to 0 and the Updates/History queries drop it. Real fetch dates are kept.
 */
class UpdatesFetchDateRepairMigration : Migration {

    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        return try {
            val context = migrationContext.get<Application>() ?: return false
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            if (prefs.getBoolean(KEY_DONE, false)) return true

            val getLibraryManga = Injekt.get<GetLibraryManga>() ?: return false
            val getChapter = Injekt.get<GetChapter>() ?: return false
            val updateChapter = Injekt.get<UpdateChapter>() ?: return false

            var reset = 0
            runCatching {
                getLibraryManga.await().forEach { item ->
                    val manga = item.manga ?: return@forEach
                    val dateAdded = manga.date_added
                    if (dateAdded <= 0L) return@forEach
                    runCatching {
                        val chapters = getChapter.awaitAll(manga, false)
                        val updates = chapters.mapNotNull { chapter ->
                            val chapterId = chapter.id ?: return@mapNotNull null
                            val fetch = chapter.date_fetch
                            if (fetch <= 0L) return@mapNotNull null
                            // Imported chapters were stamped in the import window around date_added.
                            val inImportWindow = fetch > dateAdded - 60000L && fetch <= dateAdded
                            if (!inImportWindow) return@mapNotNull null
                            ChapterUpdate(id = chapterId, dateFetch = 0L)
                        }
                        if (updates.isNotEmpty()) {
                            updateChapter.awaitAll(updates)
                            reset += updates.size
                        }
                    }
                }
            }

            runCatching { prefs.edit { putBoolean(KEY_DONE, true) } }
            Logger.i { "UpdatesFetchDateRepair(reset): reset=$reset" }
            true
        } catch (e: Throwable) {
            runCatching { co.touchlab.kermit.Logger.e(e) { "UpdatesFetchDateRepair: failed" } }
            true
        }
    }

    private companion object {
        const val KEY_DONE = "updates_fetch_date_repair_reset_done"
    }
}
