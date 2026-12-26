package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.ui.reader.ReaderPreloadRules

/**
 * The page loads of one chapter of the reader.
 *
 * Every page of the chapter joins the queue in page order when the chapter opens. Pages that are
 * already in the image cache are not queued, and a page that is already in progress is never
 * queued twice, so no page is fetched twice. [cancel] drops every page that did not start yet.
 *
 * This class holds no Android or network code, so its rules can be tested on their own.
 */
class ChapterPageQueue {

    private val waiting = ArrayDeque<Int>()
    private val running = mutableSetOf<Int>()
    private var cancelled = false

    /**
     * Fills the queue with [pageIndexes] in the given order and skips the pages that [isCached]
     * reports as already on disk. Returns the pages that joined the queue, in load order.
     */
    @Synchronized
    fun openChapter(pageIndexes: Collection<Int>, isCached: (Int) -> Boolean): List<Int> {
        cancelled = false
        waiting.clear()
        running.clear()
        val queued = pageIndexes.distinct().filterNot(isCached)
        queued.forEach { waiting.addLast(it) }
        return queued
    }

    /**
     * Moves [pageIndex] to the front of the queue, so the page that the reader asks for loads
     * next. A page that is already loading is left alone.
     */
    @Synchronized
    fun requestNow(pageIndex: Int) {
        if (cancelled || pageIndex in running) return
        waiting.remove(pageIndex)
        waiting.addFirst(pageIndex)
    }

    /**
     * Adds [pageIndexes] to the queue when they are not cached, running, or already queued.
     */
    @Synchronized
    fun addPages(pageIndexes: Collection<Int>, isCached: (Int) -> Boolean): List<Int> {
        if (cancelled) return emptyList()
        val added = mutableListOf<Int>()
        for (index in pageIndexes.distinct()) {
            if (index in running || index in waiting) continue
            if (isCached(index)) continue
            waiting.addLast(index)
            added.add(index)
        }
        return added
    }

    /**
     * Drops queued pages that are no longer within [lookAhead] pages after [currentIndex].
     * Pages that are already loading are left alone.
     */
    @Synchronized
    fun retainAhead(currentIndex: Int, lookAhead: Int): List<Int> {
        if (cancelled) return emptyList()
        val removed = mutableListOf<Int>()
        val iterator = waiting.iterator()
        while (iterator.hasNext()) {
            val index = iterator.next()
            if (index < currentIndex || index > currentIndex + lookAhead) {
                removed.add(index)
                iterator.remove()
            }
        }
        return removed
    }

    /**
     * Removes one queued page. Pages that are already loading are left alone.
     */
    @Synchronized
    fun removePage(pageIndex: Int) {
        waiting.remove(pageIndex)
    }

    /** Returns the next page to load, or null when nothing is left or the queue is cancelled. */
    @Synchronized
    fun takeNext(): Int? {
        if (cancelled) return null
        val index = waiting.removeFirstOrNull() ?: return null
        running.add(index)
        return index
    }

    /** Reports that the load of [pageIndex] ended, with or without an image. */
    @Synchronized
    fun markDone(pageIndex: Int) {
        running.remove(pageIndex)
    }

    /** Drops every page that did not start yet. Pages in progress are stopped by the caller. */
    @Synchronized
    fun cancel() {
        cancelled = true
        waiting.clear()
    }

    @Synchronized
    fun isCancelled(): Boolean = cancelled

    companion object {
        /** Indexes of the pages that stay in the small mobile-data look-ahead window. */
        fun mobileWindow(currentIndex: Int, totalPages: Int, lookAhead: Int): List<Int> =
            ReaderPreloadRules.mobileQueueIndexes(currentIndex, totalPages, lookAhead)
    }

    @Synchronized
    fun waitingCount(): Int = waiting.size
}
