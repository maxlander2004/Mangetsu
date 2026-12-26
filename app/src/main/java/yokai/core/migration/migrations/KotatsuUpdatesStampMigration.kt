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
import eu.kanade.tachiyomi.source.SourceManager

class KotatsuUpdatesStampMigration : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        return try {
            val context = migrationContext.get<Application>() ?: return false
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            if (prefs.getBoolean(KEY_DONE, false)) return true

            val getLibraryManga = Injekt.get<GetLibraryManga>() ?: return false
            val getChapter = Injekt.get<GetChapter>() ?: return false
            val updateChapter = Injekt.get<UpdateChapter>() ?: return false
            val sourceManager = Injekt.get<SourceManager>() ?: return false

            val kotatsuIds = runCatching { sourceManager.getAllKotatsuSources().map { it.id }.toSet() }
                .getOrDefault(emptySet())

            val now = System.currentTimeMillis()
            val recentWindowMs = 7L * 24 * 60 * 60 * 1000
            var changed = 0
            runCatching {
                getLibraryManga.await().forEach { item ->
                    val manga = item.manga ?: return@forEach
                    if (manga.id == null) return@forEach
                    if (manga.source !in kotatsuIds) return@forEach
                    runCatching {
                        val chapters = getChapter.awaitAll(manga, false)
                        if (chapters.isEmpty()) return@forEach
                        val newest = chapters.minByOrNull { it.source_order } ?: chapters.first()
                        val chapterId = newest.id ?: return@forEach
                        // Titles that already have a real fetch date must keep it;
                        // only missing dates get stamped.
                        if (newest.date_fetch > 0L) return@forEach
                        if (now - newest.date_fetch < recentWindowMs) return@forEach
                        runCatching {
                            updateChapter.await(ChapterUpdate(id = chapterId, dateFetch = now))
                            changed++
                        }
                    }
                }
            }

            runCatching { prefs.edit { putBoolean(KEY_DONE, true) } }
            Logger.i { "KotatsuUpdatesStamp: changed=$changed" }
            true
        } catch (e: Throwable) {
            runCatching { Logger.e(e) { "KotatsuUpdatesStamp: failed" } }
            true
        }
    }

    private companion object {
        const val KEY_DONE = "kotatsu_updates_stamp_done"
    }
}
