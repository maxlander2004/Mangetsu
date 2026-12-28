package eu.kanade.tachiyomi.ui.recents

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Tells an open History list that a chapter read time was saved. The list reloads at once, so the
 * manga that was just read moves to the top without opening another manga.
 */
object HistoryRefreshSignal {

    private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    val changes = events.asSharedFlow()

    fun notifyChanged() {
        events.tryEmit(Unit)
    }
}
