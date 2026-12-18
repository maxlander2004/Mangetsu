package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class HostRequestGate(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val jitterMaxMs: Long = 50,
    private val troubleCooldownMs: Long = 10 * 60 * 1000,
) {

    data class HostState(
        @Volatile var troubleUntil: Long = 0L,
        @Volatile var lastStart: Long = 0L,
        val active: AtomicInteger = AtomicInteger(0),
        val lock: Mutex = Mutex(),
    )

    private val states = ConcurrentHashMap<String, HostState>()

    fun state(host: String): HostState = states.getOrPut(normalize(host)) { HostState() }

    private fun normalize(host: String): String =
        host.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore(':')

    fun concurrentLimit(host: String): Int = if (inTrouble(host)) 1 else 2

    fun minGapMs(host: String): Long = if (inTrouble(host)) 1000L else 300L

    fun inTrouble(host: String): Boolean {
        val s = state(host)
        val now = clock()
        if (s.troubleUntil > now) return true
        if (s.troubleUntil != 0L && s.troubleUntil <= now) {
            s.troubleUntil = 0L
        }
        return false
    }

    fun markTrouble(host: String) {
        state(host).troubleUntil = clock() + troubleCooldownMs
    }

    fun clearTrouble(host: String) {
        state(host).troubleUntil = 0L
    }

    suspend fun <T> run(host: String, block: suspend () -> T): T {
        val key = normalize(host)
        val st = state(key)

        // Acquire a slot.
        while (true) {
            var acquired = false
            var sleepMs = 10L
            st.lock.withLock {
                val limit = if (st.troubleUntil > clock()) 1 else 2
                val gap = if (st.troubleUntil > clock()) 1000L else 300L
                if (st.active.get() < limit) {
                    val now = clock()
                    val jitter = Random.nextLong(0, jitterMaxMs + 1)
                    val waitUntil = st.lastStart + gap + jitter
                    if (now >= waitUntil) {
                        st.active.incrementAndGet()
                        st.lastStart = clock()
                        acquired = true
                    } else {
                        sleepMs = (waitUntil - now).coerceAtLeast(1)
                    }
                } else {
                    sleepMs = 10
                }
            }
            if (acquired) break
            sleeper(sleepMs)
        }

        try {
            return block()
        } catch (e: Throwable) {
            val msg = e.message.orEmpty()
            val code = (e as? HttpException)?.code
            val troubled = code in setOf(403, 429) ||
                msg.contains("403") || msg.contains("429") ||
                e is java.net.ConnectException ||
                e is java.net.SocketTimeoutException ||
                msg.contains("timeout", ignoreCase = true)
            if (troubled) markTrouble(key)
            throw e
        } finally {
            st.active.decrementAndGet()
        }
    }
}
