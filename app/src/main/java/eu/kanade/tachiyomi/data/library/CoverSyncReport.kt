package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

object CoverSyncReport {
    private const val PREFS = "cover_sync_report"
    private const val KEY_REPORT = "report"

    data class SourceStats(
        val ok: Int = 0,
        val failed: Int = 0,
        val skipped: Int = 0,
        val lastError: String? = null,
    )

    data class Report(
        val ok: Int,
        val failed: Int,
        val skipped: Int,
        val sources: Map<String, SourceStats>,
        val timestamp: Long,
    ) {
        fun summary(): String {
            val detail = sources.entries.joinToString(", ") { (name, stats) ->
                if (stats.failed > 0) {
                    "$name ${stats.failed}: ${stats.lastError ?: "failed"}"
                } else {
                    ""
                }
            }.trim().trim(',')
            val suffix = if (detail.isNotBlank()) " ($detail)" else ""
            return "Covers: $ok saved, $failed missing$suffix"
        }
    }

    fun save(context: Context, report: Report) {
        val json = JSONObject()
        json.put("ok", report.ok)
        json.put("failed", report.failed)
        json.put("skipped", report.skipped)
        json.put("timestamp", report.timestamp)
        val sources = JSONObject()
        report.sources.forEach { (name, stats) ->
            val item = JSONObject()
            item.put("ok", stats.ok)
            item.put("failed", stats.failed)
            item.put("skipped", stats.skipped)
            item.put("lastError", stats.lastError)
            sources.put(name, item)
        }
        json.put("sources", sources)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_REPORT, json.toString())
        }
    }

    fun load(context: Context): Report? {
        val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_REPORT, null) ?: return null
        return runCatching {
            val json = JSONObject(text)
            val sourcesJson = json.optJSONObject("sources") ?: JSONObject()
            val sources = linkedMapOf<String, SourceStats>()
            val keys = sourcesJson.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val item = sourcesJson.getJSONObject(name)
                sources[name] = SourceStats(
                    ok = item.optInt("ok"),
                    failed = item.optInt("failed"),
                    skipped = item.optInt("skipped"),
                    lastError = item.optString("lastError").takeIf { it.isNotBlank() },
                )
            }
            Report(
                ok = json.optInt("ok"),
                failed = json.optInt("failed"),
                skipped = json.optInt("skipped"),
                sources = sources,
                timestamp = json.optLong("timestamp"),
            )
        }.getOrNull()
    }
}