package eu.kanade.tachiyomi.ui.reader.loader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterPageQueueTest {

    @Test
    fun `opening a chapter queues every page in page order`() {
        val queue = ChapterPageQueue()

        val queued = queue.openChapter((0 until 5).toList()) { false }

        assertEquals(listOf(0, 1, 2, 3, 4), queued)
        assertEquals(listOf(0, 1, 2, 3, 4), takeAll(queue))
    }

    @Test
    fun `leaving the chapter cancels the queued pages`() {
        val queue = ChapterPageQueue()
        queue.openChapter((0 until 5).toList()) { false }
        assertEquals(0, queue.takeNext())

        queue.cancel()

        assertTrue(queue.isCancelled())
        assertEquals(0, queue.waitingCount())
        assertNull(queue.takeNext())
    }

    @Test
    fun `a cached page is not queued again`() {
        val queue = ChapterPageQueue()

        val queued = queue.openChapter((0 until 5).toList()) { index -> index == 2 }

        assertEquals(listOf(0, 1, 3, 4), queued)
        assertEquals(listOf(0, 1, 3, 4), takeAll(queue))
    }

    @Test
    fun `the page being read goes first and is never queued twice`() {
        val queue = ChapterPageQueue()
        queue.openChapter((0 until 5).toList()) { false }

        queue.requestNow(3)
        assertEquals(3, queue.takeNext())

        // The page is loading already, so a second request changes nothing.
        queue.requestNow(3)
        assertEquals(0, queue.takeNext())

        queue.markDone(3)
        assertEquals(listOf(1, 2, 4), takeAll(queue))
        assertFalse(queue.isCancelled())
    }

    @Test
    fun `mobile look ahead cancels pages that are no longer ahead`() {
        val queue = ChapterPageQueue()
        queue.openChapter((0 until 10).toList()) { false }

        queue.retainAhead(4, 2)

        assertEquals(listOf(4, 5, 6), takeAll(queue))
    }

    @Test
    fun `addPages does not queue duplicates or cached pages`() {
        val queue = ChapterPageQueue()
        queue.openChapter((0 until 3).toList()) { false }
        assertEquals(0, queue.takeNext())

        val added = queue.addPages(listOf(1, 2, 3, 4), isCached = { it == 3 })

        assertEquals(listOf(4), added)
    }

    private fun takeAll(queue: ChapterPageQueue): List<Int> = buildList {
        while (true) {
            val index = queue.takeNext() ?: break
            add(index)
        }
    }
}
