package eu.kanade.tachiyomi.data.cover

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Small persistent cache of "search other sources" results so the same title (and its
 * duplicates across sources) is never searched twice in a run, and "nothing found" is
 * remembered for 14 days.
 *
 * Key = normalized title (lowercase, punctuation and season words stripped).
 */
class CoverSearchCache(
    private val prefs: SharedPreferences? = null,
    private val ttlMs: Long = NONE_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(ttlMs: Long, clock: () -> Long) : this(null, ttlMs, clock)
    constructor(prefs: SharedPreferences?) : this(prefs, NONE_TTL_MS, System::currentTimeMillis)
    @Serializable
    data class Entry(
        val normalizedTitle: String,
        val resultUrl: String?,
        val checkedAt: Long,
        val sourcesTried: List<String> = emptyList(),
    ) {
        val isNone: Boolean get() = resultUrl.isNullOrBlank()
    }

    private val memory = ConcurrentHashMap<String, Entry>()
    private val json = Json { ignoreUnknownKeys = true }

    init {
        prefs?.let { load(it) }
    }

    @Synchronized
    fun get(normalizedTitle: String): Entry? {
        val key = normalize(normalizedTitle)
        val entry = memory[key] ?: return null
        if (entry.isNone && clock() - entry.checkedAt > ttlMs) {
            memory.remove(key)
            prefs?.edit()?.remove(key)?.apply()
            return null
        }
        return entry
    }

    @Synchronized
    fun put(
        normalizedTitle: String,
        resultUrl: String?,
        sourcesTried: List<String> = emptyList(),
        checkedAt: Long = clock(),
    ): Entry {
        val key = normalize(normalizedTitle)
        val entry = Entry(key, resultUrl?.takeIf { it.isNotBlank() }, checkedAt, sourcesTried)
        memory[key] = entry
        persist(key, entry)
        return entry
    }

    fun putNone(normalizedTitle: String, sourcesTried: List<String> = emptyList()): Entry =
        put(normalizedTitle, null, sourcesTried)

    @Synchronized
    fun isNone(normalizedTitle: String): Boolean = get(normalizedTitle)?.isNone == true

    @Synchronized
    fun isHit(normalizedTitle: String): Boolean = get(normalizedTitle)?.resultUrl != null

    @Synchronized
    fun clear() {
        memory.clear()
        prefs?.edit()?.clear()?.apply()
    }

    private fun load(prefs: SharedPreferences) {
        for ((key, value) in prefs.all) {
            val raw = value as? String ?: continue
            runCatching {
                val entry = json.decodeFromString<Entry>(raw)
                memory[key] = entry
            }
        }
    }

    private fun persist(key: String, entry: Entry) {
        prefs?.edit()?.putString(key, json.encodeToString(entry))?.apply()
    }

    companion object {
        const val NONE_TTL_MS = 14L * 24L * 60L * 60L * 1000L
        const val PREFS_NAME = "cover_search_cache"

        fun normalize(title: String): String = CoverMatching.normalizeTitle(title).replace(" ", "")

        fun from(context: Context): CoverSearchCache =
            CoverSearchCache(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}