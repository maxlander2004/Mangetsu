package eu.kanade.tachiyomi.data.cover

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Groups the AniList lookups of many titles into one request.
 *
 * A caller that arrives while a flush runs joins the next group, so a pool of cover searches
 * sends one request per group instead of one request per title. Each caller gets only the
 * candidates for the titles it asked for.
 */
class AniListBatcher(
    private val source: PublicCoverLookup,
    private val windowMs: Long = 150L,
    private val maxTitles: Int = 25,
) {
    private class Waiter(
        val titles: List<String>,
        val result: CompletableDeferred<Map<String, List<CoverCandidate>>>,
    )

    private val mutex = Mutex()
    private val waiting = mutableListOf<Waiter>()
    private var flushing = false

    /** AniList candidates for each title. Callers within [windowMs] share one request. */
    suspend fun lookup(titles: List<String>): Map<String, List<CoverCandidate>> {
        val wanted = titles.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(maxTitles)
        if (wanted.isEmpty()) return emptyMap()
        val waiter = Waiter(wanted, CompletableDeferred())
        val leads = mutex.withLock {
            waiting += waiter
            if (flushing) {
                false
            } else {
                flushing = true
                true
            }
        }
        if (leads) flush()
        return waiter.result.await()
    }

    private suspend fun flush() {
        // Give the other searches of this group the time to join.
        delay(windowMs)
        while (true) {
            val batch = mutex.withLock {
                if (waiting.isEmpty()) {
                    flushing = false
                    return
                }
                waiting.toList().also { waiting.clear() }
            }
            val titles = batch.flatMap { it.titles }.distinct().take(maxTitles)
            val answer = try {
                source.lookupAniListBatch(titles)
            } catch (e: CancellationException) {
                batch.forEach { it.result.cancel(e) }
                mutex.withLock { flushing = false }
                throw e
            } catch (e: Throwable) {
                emptyMap<String, List<CoverCandidate>>()
            }
            for (waiter in batch) {
                waiter.result.complete(waiter.titles.associateWith { title -> answer[title].orEmpty() })
            }
        }
    }
}
