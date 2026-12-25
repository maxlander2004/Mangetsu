package eu.kanade.tachiyomi.ui.reader.loader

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

    @Synchronized
    fun waitingCount(): Int = waiting.size
}
