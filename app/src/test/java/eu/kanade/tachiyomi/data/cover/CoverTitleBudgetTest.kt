package eu.kanade.tachiyomi.data.cover

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.system.measureTimeMillis

class CoverTitleBudgetTest {

    @Test
    fun blockingSourceReturnsWithinTitleBudget() = runBlocking {
        val elapsed = measureTimeMillis {
            val result = withTimeoutOrNull(12_000L) {
                kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                    Thread.sleep(30_000L)
                    "found"
                }
            }
            assertNull(result)
        }
        assertTrue(elapsed < 13_000L)
    }

    @Test
    fun eightSecondTitleBudgetEndsWithinEightSeconds() = runBlocking {
        val elapsed = measureTimeMillis {
            // Step A (3s) + B (2s) + C (3s) = 8s total; a 20s hang must abort.
            val a = withTimeoutOrNull(3_000L) { delay(20_000L); "a" }
            val b = if (a == null) withTimeoutOrNull(2_000L) { delay(20_000L); "b" } else a
            val c = if (b == null) withTimeoutOrNull(3_000L) { delay(20_000L); "c" } else b
            assertNull(c)
        }
        assertTrue(elapsed < 9_000L)
    }
}