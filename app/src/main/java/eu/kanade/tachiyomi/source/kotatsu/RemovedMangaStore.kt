package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context

object RemovedMangaStore {
    private const val PREFS = "mangetsu_removed_manga"
    private const val KEY = "ids"

    fun isRemoved(context: Context, mangaId: Long?): Boolean =
        mangaId != null && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet())?.contains(mangaId.toString()) == true
}