package eu.kanade.tachiyomi.util.system

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CancellationRethrowTest {

    @Test
    fun `cancellation is rethrown and not handled as an error`() {
        val error = CancellationException("cancelled by user")
        var handledAsError = false
        try {
            try {
                throw error
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
                handledAsError = true
            }
        } catch (e: CancellationException) {
            assertSame(error, e)
        }
        assertEquals(false, handledAsError)
    }

    @Test
    fun `normal error is not rethrown`() {
        var caught: Throwable? = null
        try {
            throw IllegalStateException("network failed")
        } catch (e: Throwable) {
            e.rethrowIfCancellation()
            caught = e
        }
        assertEquals("network failed", caught?.message)
    }

    @Test
    fun `assertThrows catches cancellation from helper`() {
        assertThrows<CancellationException> {
            try {
                throw CancellationException("stop")
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
            }
        }
    }
}
