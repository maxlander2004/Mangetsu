package eu.kanade.tachiyomi.data.library

import androidx.compose.runtime.mutableStateListOf
import eu.kanade.tachiyomi.domain.manga.models.Manga

object UpdateErrorStore {
    enum class Cause { REMOVED, SOURCE, NETWORK, APP }

    data class Entry(
        val mangaId: Long?,
        val title: String,
        val sourceName: String,
        val sourceId: Long?,
        val mangaUrl: String?,
        val publicUrl: String?,
        val cause: Cause,
        val message: String?,
    )

    val entries = mutableStateListOf<Entry>()

    fun set(entries: List<Entry>) {
        this.entries.clear()
        this.entries.addAll(entries)
    }

    fun clear() = entries.clear()
}