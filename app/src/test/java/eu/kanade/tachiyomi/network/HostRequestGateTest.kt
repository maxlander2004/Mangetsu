package eu.kanade.tachiyomi.network

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class HostRequestGateTest {

    @Test
    fun limitsConcurrentRequestsPerHost() = runBlocking {
        val gate = HostRequestGate()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val jobs = coroutineScope {
            (1..3).map {
                async {
                    gate.run("example.com") {
                        val cur = active.incrementAndGet()
                        maxActive.updateAndGet { m -> maxOf(m, cur) }
                        delay(100)
                        active.decrementAndGet()
                    }
                }
            }
        }
        jobs.awaitAll()
        assertTrue(maxActive.get() <= 2, "max active was ${maxActive.get()}")
    }

    @Test
    fun spacesRequestsOnSameHost() = runBlocking {
        val gate = HostRequestGate()
        val start = System.currentTimeMillis()
        gate.run("example.com") { }
        gate.run("example.com") { }
        val elapsed = System.currentTimeMillis() - start
        assertTrue(elapsed >= 280, "elapsed was $elapsed")
    }

    @Test
    fun troubleReducesLimitAndIncreasesGap() {
        val gate = HostRequestGate()
        gate.markTrouble("example.com")
        org.junit.jupiter.api.Assertions.assertEquals(1, gate.concurrentLimit("example.com"))
        org.junit.jupiter.api.Assertions.assertEquals(1000L, gate.minGapMs("example.com"))
    }
}
