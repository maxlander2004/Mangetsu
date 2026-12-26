package eu.kanade.tachiyomi.ui.reader

/**
 * Small rules used by the reader when its source list is not registered yet.
 */
object ReaderSourceInitRules {

    /**
     * True when the reader should wait for the source list to load before resolving
     * the manga's source.
     */
    fun needsSourceWait(availableSourceCount: Int): Boolean = availableSourceCount <= 0

    /**
     * True when [sourceId] is available in the currently registered source list.
     */
    fun canUseSource(sourceId: Long, availableSourceIds: Set<Long>): Boolean =
        sourceId in availableSourceIds
}
