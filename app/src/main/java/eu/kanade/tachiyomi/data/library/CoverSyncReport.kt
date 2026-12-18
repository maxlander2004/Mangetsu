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
        val invalid: Int = 0,
        val durationMs: Long = 0L,
    ) {
        fun diagnostics(): String {
        val lines = mutableListOf<String>()
        lines.add("Covers: ${ok} saved, ${failed} still missing, $invalid invalid removed, $skipped already valid")
        if (durationMs > 0) lines.add("Time: ${durationMs / 1000}s")
        sources.forEach { (name, stats) ->
            lines.add("  $name: saved ${stats.ok}, failed ${stats.failed}, skipped ${stats.skipped}" +
                (stats.lastError?.let { ", last error: $it" } ?: ""))
        }
        return lines.joinToString("\n")
    }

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
        json.put("invalid", report.invalid)
        json.put("durationMs", report.durationMs)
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
                invalid = json.optInt("invalid"),
                durationMs = json.optLong("durationMs"),
            )
        }.getOrNull()
    }
}