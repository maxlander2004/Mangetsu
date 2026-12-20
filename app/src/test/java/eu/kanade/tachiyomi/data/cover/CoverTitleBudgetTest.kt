package eu.kanade.tachiyomi.data.cover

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
}