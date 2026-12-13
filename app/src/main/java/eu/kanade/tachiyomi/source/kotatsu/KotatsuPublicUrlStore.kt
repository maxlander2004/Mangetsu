package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context

/**
 * Remembers the real public URL of a Kotatsu manga (the one Kotatsu keeps in
 * `publicUrl`) across process restarts. Kotatsu sources such as Webtoons store
 * only a numeric id in `url` and need the full public URL to build requests.
 */
class KotatsuPublicUrlStore(context: Context) {

    private val prefs = context.getSharedPreferences("kotatsu_public_urls", Context.MODE_PRIVATE)

    private fun key(sourceId: Long, url: String): String = "$sourceId|$url"

    fun put(sourceId: Long, url: String, publicUrl: String) {
        if (url.isBlank() || publicUrl.isBlank()) return
        if (prefs.size() >= MAX_ENTRIES) {
            prefs.edit().clear().apply()
        }
        prefs.edit().putString(key(sourceId, url), publicUrl).apply()
    }

    fun get(sourceId: Long, url: String): String? {
        if (url.isBlank()) return null
        return prefs.getString(key(sourceId, url), null)
    }

    private fun android.content.SharedPreferences.size(): Int = all.size

    companion object {
        private const val MAX_ENTRIES = 2000
    }
}