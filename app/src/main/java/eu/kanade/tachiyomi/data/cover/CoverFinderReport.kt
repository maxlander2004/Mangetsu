package eu.kanade.tachiyomi.data.cover

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Persisted result of "Find missing covers". */
object CoverFinderReport {
    data class NotFound(val mangaId: Long, val title: String)
    data class Report(
        val total: Int = 0,
        val done: Int = 0,
        val ownSource: Int = 0,
        val otherSources: Int = 0,
        val databases: Int = 0,
        val notFound: List<NotFound> = emptyList(),
        val running: Boolean = false,
        val timestamp: Long = 0L,
    ) {
        fun summary(): String =
            "Found from own source $ownSource, from other sources $otherSources, " +
                "from databases $databases, not found ${notFound.size}"
    }

    private const val PREFS = "cover_finder_report"
    private const val KEY = "last_report"

    fun save(context: Context, report: Report) {
        runCatching {
            val json = JSONObject()
                .put("total", report.total)
                .put("done", report.done)
                .put("ownSource", report.ownSource)
                .put("otherSources", report.otherSources)
                .put("databases", report.databases)
                .put("running", report.running)
                .put("timestamp", report.timestamp)
            val arr = JSONArray()
            report.notFound.forEach { item ->
                arr.put(JSONObject().put("mangaId", item.mangaId).put("title", item.title))
            }
            json.put("notFound", arr)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putString(KEY, json.toString())
            }
        }
    }

    fun load(context: Context): Report? {
        val text = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return null
        return runCatching {
            val json = JSONObject(text)
            val notFound = mutableListOf<NotFound>()
            val arr = json.optJSONArray("notFound") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                notFound.add(NotFound(obj.optLong("mangaId"), obj.optString("title")))
            }
            Report(
                total = json.optInt("total"),
                done = json.optInt("done"),
                ownSource = json.optInt("ownSource"),
                otherSources = json.optInt("otherSources"),
                databases = json.optInt("databases"),
                notFound = notFound,
                running = json.optBoolean("running"),
                timestamp = json.optLong("timestamp"),
            )
        }.getOrNull()
    }
}
