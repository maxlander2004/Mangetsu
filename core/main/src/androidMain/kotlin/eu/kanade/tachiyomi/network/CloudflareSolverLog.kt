package eu.kanade.tachiyomi.network

import co.touchlab.kermit.Logger

/**
 * In-memory log of Cloudflare solve attempts (no cookie values).
 * CrashLogUtil adds it to the Dump logs report.
 */
object CloudflareSolverLog {
    private const val MAX_ENTRIES = 30
    private val entries = ArrayDeque<String>()

    fun record(host: String, attempt: Int, result: String, durationMs: Long) {
        record(host, "hidden", result, durationMs, attempt = attempt)
    }

    fun record(
        host: String,
        mode: String,
        result: String,
        durationMs: Long,
        webViewVersion: String = "unknown",
        httpCode: Int = 0,
        cfMitigated: String? = null,
        attempt: Int? = null,
        userAgentMode: String = "webview",
        userAgent: String? = null,
    ) {
        val line = buildString {
            append("Cloudflare solve host=$host")
            if (attempt != null) append(" attempt=$attempt")
            append(" mode=$mode")
            append(" result=$result")
            append(" ms=$durationMs")
            append(" webview=$webViewVersion")
            append(" http=$httpCode")
            val mitigated = cfMitigated ?: "none"
            append(" cf-mitigated=$mitigated")
            append(" ua-mode=$userAgentMode")
            userAgent?.takeIf { it.isNotBlank() }?.let { append(" ua=${it.take(80)}") }
        }
        Logger.i { line }
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun record(
        host: String,
        mode: String,
        result: CloudflareSolveResult,
        durationMs: Long,
        webViewVersion: String = "unknown",
        httpCode: Int = 0,
        cfMitigated: String? = null,
        userAgentMode: String = "webview",
        userAgent: String? = null,
    ) {
        record(
            host,
            mode,
            result.toLogToken(),
            durationMs,
            webViewVersion,
            httpCode,
            cfMitigated,
            userAgentMode = userAgentMode,
            userAgent = userAgent,
        )
    }

    fun text(): String = synchronized(entries) { entries.joinToString("\n") }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}
