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
import yokai.domain.manga.models.MangaUpdate
import yokai.domain.manga.interactor.UpdateManga

/**
 * One-time repair: chapters that never got a fetch date (0) are invisible in Updates.
 * Stamp them with their upload date when it exists, otherwise with the date the title
 * entered the library (or now), so they show up instead of being dropped.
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
            val updateManga = Injekt.get<UpdateManga>() ?: return false

            val now = System.currentTimeMillis()
            var repaired = 0

            runCatching {
                getLibraryManga.await().forEach { item ->
                    val manga = item.manga ?: return@forEach
                    val mangaId = manga.id ?: return@forEach

                    // Make sure the title has a date_added, so imported chapters have an anchor.
                    if (manga.date_added <= 0L) {
                        runCatching {
                            updateManga.await(MangaUpdate(id = mangaId, dateAdded = now))
                            manga.date_added = now
                        }
                    }

                    runCatching {
                        val chapters = getChapter.awaitAll(manga, false)
                        val updates = chapters.mapNotNull { chapter ->
                            val chapterId = chapter.id ?: return@mapNotNull null
                            if (chapter.date_fetch > 0L) return@mapNotNull null
                            val stamped = when {
                                chapter.date_upload > 0L -> chapter.date_upload
                                manga.date_added > 0L -> manga.date_added
                                else -> now
                            }
                            ChapterUpdate(id = chapterId, dateFetch = stamped)
                        }
                        if (updates.isNotEmpty()) {
                            updateChapter.awaitAll(updates)
                            repaired += updates.size
                        }
                    }
                }
            }

            runCatching { prefs.edit { putBoolean(KEY_DONE, true) } }
            Logger.i { "UpdatesFetchDateRepair: repaired=$repaired" }
            true
        } catch (e: Throwable) {
            runCatching { co.touchlab.kermit.Logger.e(e) { "UpdatesFetchDateRepair: failed" } }
            true
        }
    }

    private companion object {
        const val KEY_DONE = "updates_fetch_date_repair_done"
    }
}
