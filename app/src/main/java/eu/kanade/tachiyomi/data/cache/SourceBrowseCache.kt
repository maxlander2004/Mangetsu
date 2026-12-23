package eu.kanade.tachiyomi.data.cache

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

class SourceBrowseCache(private val ttlMs: Long = 5 * 60 * 1000L) {
    data class Entry(val data: Any, val expiresAt: Long)

    private val store = ConcurrentHashMap<String, Entry>()

    fun get(key: String, now: Long = System.currentTimeMillis()): Any? {
        val entry = store[key] ?: return null
        if (now >= entry.expiresAt) {
            store.remove(key)
            return null
        }
        return entry.data
    }

    fun put(key: String, data: Any, now: Long = System.currentTimeMillis()) {
        store[key] = Entry(data, now + ttlMs)
    }

    fun invalidate(key: String) {
        store.remove(key)
    }

    fun clear() {
        store.clear()
    }
}

object SourceBrowseCacheHolder {
    val cache = SourceBrowseCache()
}