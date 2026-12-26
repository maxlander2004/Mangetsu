package eu.kanade.tachiyomi.data.library

import android.content.Context
import androidx.core.content.edit
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Data store for the last library update: per-title entries, the summary of the
 * last run and the failures grouped by source. The last run is persisted so the
 * result screen can be opened from the notification later.
 */
object LibraryUpdateReport {

    data class Entry(val title: String, val result: String)

    data class Failure(
        val title: String,
        val sourceId: Long,
        val sourceName: String,
        val mangaUrl: String?,
        val publicUrl: String?,
        val message: String,
    )

    data class SourceGroup(
        val sourceId: Long,
        val sourceName: String,
        val failed: Int,
        val total: Int,
        val message: String,
        val collapsed: Boolean,
    )

    data class Run(
        val checked: Int,
        val newChapters: Int,
        val noChange: Int,
        val coverFixed: Int,
        val coverExpressOwn: Int = 0,
        val coverExpressOther: Int = 0,
        val coverExpressMissing: Int = 0,
        val failed: Int,
        val notChecked: Int = 0,
        val needsCaptcha: Int = 0,
        val captchaTitles: List<String> = emptyList(),
        val failures: List<Failure>,
        val sourceGroups: List<SourceGroup>,
        val timestamp: Long,
        val cancelled: Boolean = false,
    ) {
        fun summary(): String =
            "Checked $checked, new chapters in $newChapters, no change $noChange, " +
                "cover fixed $coverFixed, failed $failed, not checked $notChecked, needs captcha $needsCaptcha" +
                if (coverExpressOwn + coverExpressOther + coverExpressMissing > 0)
                    ", Covers: ${coverExpressOwn + coverExpressOther} filled (own $coverExpressOwn, other $coverExpressOther), $coverExpressMissing still missing"
                else ""

        fun reportText(): String = buildString {
            appendLine(summary())
            if (cancelled) appendLine("(cancelled)")
            if (captchaTitles.isNotEmpty()) {
                appendLine()
                appendLine("Needs captcha (${captchaTitles.size}):")
                captchaTitles.forEach { title -> appendLine("  - $title") }
            }
            sourceGroups.forEach { group ->
                appendLine()
                if (group.collapsed) {
                    appendLine("${group.sourceName}: ${group.failed} of ${group.total} failed, ${group.message}")
                } else {
                    appendLine("${group.sourceName}: ${group.failed} of ${group.total} failed")
                    failures.filter { it.sourceId == group.sourceId }.forEach { failure ->
                        appendLine("  - ${failure.title}: ${errorKind(failure.message)}")
                    }
                }
            }
        }
    }

    private const val PREFS = "library_update_report"
    private const val KEY_RUN = "last_run"

    private val entries = ConcurrentHashMap<String, String>()

    @Volatile
    private var lastRun: Run? = null

    fun record(title: String, result: String) {
        entries[title] = result
    }

    fun clear() {
        entries.clear()
    }

    fun entries(): List<Entry> = entries.map { Entry(it.key, it.value) }.sortedBy { it.title }

    fun text(): String {
        if (entries.isEmpty()) return lastRun?.summary() ?: "No library update has run yet."
        return entries().joinToString("\n") { "${it.title}: ${it.result}" }
    }

    fun currentRun(): Run? = lastRun

    fun saveRun(context: Context, run: Run) {
        lastRun = run
        runCatching {
            val json = JSONObject()
            json.put("checked", run.checked)
            json.put("newChapters", run.newChapters)
            json.put("noChange", run.noChange)
            json.put("coverFixed", run.coverFixed)
            json.put("coverExpressOwn", run.coverExpressOwn)
            json.put("coverExpressOther", run.coverExpressOther)
            json.put("coverExpressMissing", run.coverExpressMissing)
            json.put("failed", run.failed)
            json.put("notChecked", run.notChecked)
            json.put("needsCaptcha", run.needsCaptcha)
            json.put("captchaTitles", JSONArray(run.captchaTitles))
            json.put("timestamp", run.timestamp)
            json.put("cancelled", run.cancelled)
            val failures = JSONArray()
            run.failures.forEach { f ->
                failures.put(
                    JSONObject()
                        .put("title", f.title)
                        .put("sourceId", f.sourceId)
                        .put("sourceName", f.sourceName)
                        .put("mangaUrl", f.mangaUrl)
                        .put("publicUrl", f.publicUrl)
                        .put("message", f.message),
                )
            }
            json.put("failures", failures)
            val groups = JSONArray()
            run.sourceGroups.forEach { g ->
                groups.put(
                    JSONObject()
                        .put("sourceId", g.sourceId)
                        .put("sourceName", g.sourceName)
                        .put("failed", g.failed)
                        .put("total", g.total)
                        .put("message", g.message)
                        .put("collapsed", g.collapsed),
                )
            }
            json.put("sourceGroups", groups)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putString(KEY_RUN, json.toString())
            }
        }
    }

    fun loadRun(context: Context): Run? {
        lastRun?.let { return it }
        val text = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RUN, null) ?: return null
        return runCatching {
            val json = JSONObject(text)
            val failures = mutableListOf<Failure>()
            val failuresJson = json.optJSONArray("failures") ?: JSONArray()
            for (i in 0 until failuresJson.length()) {
                val f = failuresJson.getJSONObject(i)
                failures.add(
                    Failure(
                        title = f.optString("title"),
                        sourceId = f.optLong("sourceId"),
                        sourceName = f.optString("sourceName"),
                        mangaUrl = f.optString("mangaUrl").takeIf { it.isNotBlank() && it != "null" },
                        publicUrl = f.optString("publicUrl").takeIf { it.isNotBlank() && it != "null" },
                        message = f.optString("message"),
                    ),
                )
            }
            val groups = mutableListOf<SourceGroup>()
            val groupsJson = json.optJSONArray("sourceGroups") ?: JSONArray()
            for (i in 0 until groupsJson.length()) {
                val g = groupsJson.getJSONObject(i)
                groups.add(
                    SourceGroup(
                        sourceId = g.optLong("sourceId"),
                        sourceName = g.optString("sourceName"),
                        failed = g.optInt("failed"),
                        total = g.optInt("total"),
                        message = g.optString("message"),
                        collapsed = g.optBoolean("collapsed"),
                    ),
                )
            }
            Run(
                checked = json.optInt("checked"),
                newChapters = json.optInt("newChapters"),
                noChange = json.optInt("noChange"),
                coverFixed = json.optInt("coverFixed"),
                coverExpressOwn = json.optInt("coverExpressOwn"),
                coverExpressOther = json.optInt("coverExpressOther"),
                coverExpressMissing = json.optInt("coverExpressMissing"),
                failed = json.optInt("failed"),
                notChecked = json.optInt("notChecked"),
                needsCaptcha = json.optInt("needsCaptcha"),
                captchaTitles = buildList {
                    val array = json.optJSONArray("captchaTitles") ?: JSONArray()
                    for (i in 0 until array.length()) add(array.optString(i))
                },
                failures = failures,
                sourceGroups = groups,
                timestamp = json.optLong("timestamp"),
                cancelled = json.optBoolean("cancelled"),
            ).also { lastRun = it }
        }.getOrNull()
    }

    /** Turns a failure message into a plain error kind for the result report. */
    fun errorKind(message: String?): String {
        val msg = message.orEmpty()
        return when {
            msg.contains("captcha", ignoreCase = true) ||
                msg.contains("security verification", ignoreCase = true) ||
                msg.contains("Performing", ignoreCase = true) -> "needs captcha"
            msg.contains("This source has moved", ignoreCase = true) ||
                msg.contains("404", ignoreCase = true) ||
                msg.contains("not on source", ignoreCase = true) -> "source moved"
            msg.contains("No chapters", ignoreCase = true) -> "no chapters"
            msg.contains("502", ignoreCase = true) || msg.contains("522", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ||
                msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("UnknownHost", ignoreCase = true) ||
                msg.contains("no connection", ignoreCase = true) ||
                msg.contains("unreachable", ignoreCase = true) -> "site down"
            msg.contains("Cloudflare", ignoreCase = true) -> "needs captcha"
            msg.isBlank() -> "error"
            else -> shortCause(msg)
        }
    }

    /** Turns a failure message into a short, readable cause for the result screen. */
    fun shortCause(message: String?): String {
        val msg = message.orEmpty()
        val code = Regex("\\b(4\\d\\d|5\\d\\d)\\b").find(msg)?.value
        return when {
            msg.contains("Cloudflare", ignoreCase = true) || msg.contains("cf-mitigated", ignoreCase = true) ->
                if (code != null) "Cloudflare, HTTP $code" else "Cloudflare"
            code != null -> "HTTP $code"
            msg.contains("timeout", ignoreCase = true) -> "timeout"
            msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("UnknownHost", ignoreCase = true) -> "no connection to the site"
            msg.contains("no book", ignoreCase = true) || msg.contains("404", ignoreCase = true) ||
                msg.contains("not on source", ignoreCase = true) -> "not on source anymore"
            msg.isBlank() -> "error"
            else -> msg.take(80)
        }
    }
}
