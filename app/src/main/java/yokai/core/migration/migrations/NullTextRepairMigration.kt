package yokai.core.migration.migrations

import android.app.Application
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.util.text.cleanSourceText
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.migration.Migration
import yokai.core.migration.MigrationContext
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate

class NullTextRepairMigration : Migration {

    override val version: Float = 193f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val context = migrationContext.get<Application>() ?: return false
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.getBoolean(KEY_DONE, false)) return true

        val getLibraryManga = Injekt.get<GetLibraryManga>() ?: return false
        val getChapter = Injekt.get<GetChapter>() ?: return false
        val updateManga = Injekt.get<UpdateManga>() ?: return false
        val updateChapter = Injekt.get<UpdateChapter>() ?: return false

        var changed = 0
        getLibraryManga.await().forEach { item ->
            val manga = item.manga
            val cleanedTitle = manga.title.cleanSourceText()
            val titleUpdate = if (cleanedTitle == null) {
                val slug = manga.url.substringAfterLast('/').replace('-', ' ').replace('_', ' ').trim()
                if (slug.isNotBlank()) slug else "Unknown"
            } else {
                cleanedTitle
            }
            val needsMangaUpdate = cleanedTitle == null || titleUpdate != manga.title
            if (needsMangaUpdate) {
                runCatching {
                    updateManga.await(
                        MangaUpdate(
                            id = manga.id!!,
                            title = titleUpdate,
                            initialized = if (cleanedTitle == null) false else null,
                        ),
                    )
                    changed++
                }.onFailure { Logger.e(it) { "NullTextRepair: manga update failed" } }
            }

            runCatching {
                val chapters = getChapter.awaitAll(manga, false)
                val updates = chapters.mapNotNull { chapter ->
                    val cleanedName = chapter.name.cleanSourceText()
                    val newName = if (cleanedName == null || cleanedName.equals("null", ignoreCase = true)) {
                        if (chapter.chapter_number > 0f) {
                            "Chapter " + if (chapter.chapter_number == chapter.chapter_number.toInt().toFloat()) {
                                chapter.chapter_number.toInt().toString()
                            } else {
                                chapter.chapter_number.toString()
                            }
                        } else {
                            "Chapter"
                        }
                    } else {
                        cleanedName.replace(Regex("(?i)(\\s*[:\\-]\\s*null|\\s+null)\\s*$"), "").trim().ifBlank { "Chapter" }
                    }
                    if (newName != chapter.name) {
                        ChapterUpdate(id = chapter.id!!, name = newName)
                    } else {
                        null
                    }
                }
                if (updates.isNotEmpty()) {
                    updateChapter.awaitAll(updates)
                    changed += updates.size
                }
            }.onFailure { Logger.e(it) { "NullTextRepair: chapter update failed" } }
        }

        prefs.edit { putBoolean(KEY_DONE, true) }
        Logger.i { "NullTextRepair: changed=$changed" }
        return true
    }

    private companion object {
        const val KEY_DONE = "null_text_repair_done"
    }
}