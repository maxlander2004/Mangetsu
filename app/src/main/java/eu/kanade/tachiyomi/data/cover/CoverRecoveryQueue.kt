package eu.kanade.tachiyomi.data.cover

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent queue of titles whose cover is missing. Anything that discovers a missing cover
 * only enqueues ids here; one [CoverRecoveryCoordinator] consumes the queue.
 */
class CoverRecoveryQueue(
    private val prefs: SharedPreferences? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(clock: () -> Long) : this(null, clock)
    constructor() : this(null, System::currentTimeMillis)

    enum class State { PENDING, IN_PROGRESS, DONE, NOT_FOUND, FAILED }

    @Serializable
    data class Item(
        val id: Long,
        val state: State = State.PENDING,
        val priority: Int = 0,
        val enqueuedAt: Long = 0L,
        val updatedAt: Long = 0L,
        val retryAt: Long = 0L,
        val notFoundAt: Long = 0L,
    )

    private val items = ConcurrentHashMap<Long, Item>()
    private val json = Json { ignoreUnknownKeys = true }

    init {
        prefs?.let { load(it) }
        // Resume after process death: IN_PROGRESS -> PENDING.
        resetInProgress()
    }

    @Synchronized
    fun enqueue(id: Long, priority: Int = 0): Item {
        val now = clock()
        val existing = items[id]
        val item = if (existing == null || existing.state == State.DONE) {
            Item(id = id, state = State.PENDING, priority = priority, enqueuedAt = now, updatedAt = now)
        } else {
            existing.copy(priority = maxOf(existing.priority, priority), updatedAt = now)
        }
        items[id] = item
        persist()
        return item
    }

    fun enqueueAll(ids: Iterable<Long>, priority: Int = 0): List<Item> = ids.map { enqueue(it, priority) }

    @Synchronized
    fun markInProgress(id: Long): Item? {
        val item = items[id] ?: return null
        val updated = item.copy(state = State.IN_PROGRESS, updatedAt = clock())
        items[id] = updated
        persist()
        return updated
    }

    @Synchronized
    fun markDone(id: Long): Item? {
        val item = items[id] ?: return null
        val updated = item.copy(state = State.DONE, updatedAt = clock())
        items[id] = updated
        persist()
        return updated
    }

    @Synchronized
    fun markNotFound(id: Long, at: Long = clock()): Item? {
        val item = items[id] ?: return null
        val updated = item.copy(state = State.NOT_FOUND, notFoundAt = at, updatedAt = at)
        items[id] = updated
        persist()
        return updated
    }

    @Synchronized
    fun markFailed(id: Long, retryAt: Long = clock() + 60_000L): Item? {
        val item = items[id] ?: return null
        val updated = item.copy(state = State.FAILED, retryAt = retryAt, updatedAt = clock())
        items[id] = updated
        persist()
        return updated
    }

    @Synchronized
    fun state(id: Long): State? = items[id]?.state

    @Synchronized
    fun item(id: Long): Item? = items[id]

    @Synchronized
    fun all(): List<Item> = items.values.toList()

    @Synchronized
    fun pending(): List<Item> =
        items.values.filter { it.state == State.PENDING || it.state == State.FAILED && clock() >= it.retryAt }
            .sortedWith(compareByDescending<Item> { it.priority }.thenBy { it.enqueuedAt })

    @Synchronized
    fun inProgress(): List<Item> = items.values.filter { it.state == State.IN_PROGRESS }

    @Synchronized
    fun next(): Item? = pending().firstOrNull()

    @Synchronized
    fun resetInProgress() {
        var changed = false
        for (id in items.keys.toList()) {
            val item = items[id] ?: continue
            if (item.state == State.IN_PROGRESS) {
                items[id] = item.copy(state = State.PENDING, updatedAt = clock())
                changed = true
            }
        }
        if (changed) persist()
    }

    @Synchronized
    fun remove(id: Long) {
        items.remove(id)
        persist()
    }

    /** Drops finished items, so the stored queue does not grow without limit. */
    @Synchronized
    fun pruneDone() {
        var changed = false
        for (id in items.keys.toList()) {
            if (items[id]?.state == State.DONE) {
                items.remove(id)
                changed = true
            }
        }
        if (changed) persist()
    }

    @Synchronized
    fun clear() {
        items.clear()
        persist()
    }

    @Synchronized
    fun counts(): Map<State, Int> = items.values.groupingBy { it.state }.eachCount()

    private fun load(prefs: SharedPreferences) {
        val raw = prefs.getString(KEY_DATA, null) ?: return
        runCatching {
            val list = json.decodeFromString<List<Item>>(raw)
            items.clear()
            list.forEach { items[it.id] = it }
        }
    }

    private fun persist() {
        prefs?.edit()?.putString(KEY_DATA, json.encodeToString(items.values.toList()))?.apply()
    }

    companion object {
        private const val KEY_DATA = "cover_recovery_queue"
        fun from(context: Context): CoverRecoveryQueue =
            CoverRecoveryQueue(context.applicationContext.getSharedPreferences("cover_recovery_queue", Context.MODE_PRIVATE))
    }
}