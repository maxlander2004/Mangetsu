package eu.kanade.tachiyomi.source.kotatsu

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.network.HttpException

/** Returns true when the device currently has an internet-capable network. */
fun isNetworkAvailable(context: Context?): Boolean {
    val appContext = context?.applicationContext
    val cm = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: runCatching { Injekt.get<Application>() }.getOrNull()
            ?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/**
 * Turns a parser/network exception into a short, plain message suitable for a
 * toast or the reader error view. The raw exception is still logged separately.
 *
 * @param networkAvailable when null, it is checked from the system at call time.
 */
fun Throwable.toReadableMessage(
    networkAvailable: Boolean? = null,
    repeatedDnsFailure: Boolean = false,
    dohFallbackFailed: Boolean = true,
    controlHostResolved: Boolean = true,
): String {
    val net = networkAvailable ?: isNetworkAvailable(runCatching { Injekt.get<Application>() }.getOrNull())
    val message = message.orEmpty()
    val host = extractHost(message) ?: extractHost(cause?.message.orEmpty())
    val hostText = host ?: "the server"

    // Host resolution failure.
    val isHostResolution = this is java.net.UnknownHostException ||
        message.contains("Unable to resolve host", ignoreCase = true)
    if (isHostResolution) {
        if (!net) return "No internet connection"
        val closed = if (host != null) {
            DnsFailureTracker.recordFailure(host, dohFailed = dohFallbackFailed, controlResolved = controlHostResolved)
            repeatedDnsFailure || DnsFailureTracker.isLikelyClosed(host)
        } else {
            false
        }
        return if (host != null) {
            if (closed) "$host may be closed or has moved" else "Couldn't reach $host right now. Check your connection and try again."
        } else {
            if (closed) "Host may be closed or has moved" else "Couldn't reach the server right now. Check your connection and try again."
        }
    }

    // HTTP status codes (HttpException or text).
    val code = httpCode(this)
    when (code) {
        410 -> return if (host != null) "$host has removed this page (410). The source may be closed." else "This page has been removed (410). The source may be closed."
        403 -> return "Blocked by Cloudflare (open in WebView)"
        429 -> return "Too many requests; slowing down"
        404 -> return if (host != null) "HTTP 404 on $host. The site may have moved or the parser is out of date." else "HTTP 404. The site may have moved or the parser is out of date."
    }
    if (message.contains("410")) return if (host != null) "$host has removed this page (410). The source may be closed." else "This page has been removed (410). The source may be closed."
    if (message.contains("403") || message.contains("Cloudflare", ignoreCase = true) || message.contains("cf-mitigated", ignoreCase = true)) {
        return "Blocked by Cloudflare (open in WebView)"
    }
    if (message.contains("429")) return "Too many requests; slowing down"

    return when {
        this is java.net.ConnectException ->
            "Could not connect to $hostText (server refused or dropped the connection). The site may be down or blocking requests."

        this is java.net.SocketException -> {
            val m = message.lowercase()
            if (m.contains("reset") || m.contains("abort") || m.contains("broken pipe")) {
                "Connection to $hostText was reset"
            } else {
                "Connection to $hostText failed"
            }
        }

        this is javax.net.ssl.SSLHandshakeException ||
            this is javax.net.ssl.SSLPeerUnverifiedException ||
            (this::class.simpleName?.contains("CertPathValidator") == true) ||
            message.contains("CertPathValidator", ignoreCase = true) ||
            message.contains("SSLHandshake", ignoreCase = true) ->
            "Secure connection to $hostText failed (certificate not trusted). Check your phone's date and time."

        this is java.net.SocketTimeoutException ||
            message.contains("timeout", ignoreCase = true) ->
            "Request timed out"

        message.contains("cloudflare", ignoreCase = true) ||
            message.contains("challenge", ignoreCase = true) ->
            "Blocked by Cloudflare (open in WebView)"

        message.trimStart().startsWith("<") ||
            message.contains("<!doctype", ignoreCase = true) ||
            message.contains("<html", ignoreCase = true) ->
            "Site returned a web page instead of data"

        this is org.json.JSONException ||
            this::class.simpleName?.contains("ParseException") == true ||
            message.contains("parser", ignoreCase = true) -> {
            val wrongContent = message.trimStart().startsWith("<") ||
                message.contains("<!doctype", ignoreCase = true) ||
                message.contains("<html", ignoreCase = true) ||
                message.contains("expected", ignoreCase = true) ||
                message.contains("missing field", ignoreCase = true) ||
                message.contains("HTTP 200", ignoreCase = true)
            if (wrongContent) {
                "Site changed (parser outdated): ${detailMessage()}"
            } else {
                detailMessage()
            }
        }

        else -> detailMessage()
    }
}

/** Real error text for the log and the error view. Never just "Unknown error". */
fun Throwable.detailMessage(): String {
    val name = this::class.simpleName ?: this::class.java.name
    val text = message.orEmpty().replace('\n', ' ').trim()
    // Skip a bare "Exception:" prefix produced by java.lang.Exception wrappers so the
    // underlying readable message is shown instead of "Exception: <message>".
    val stripped = text.removePrefix("Exception:").trim()
    val body = if (name == "Exception" && stripped.isNotBlank()) stripped else text
    return if (body.isBlank()) name.take(160) else {
        if (name == "Exception" && stripped.isNotBlank()) body.take(160)
        else "$name: $body".take(160)
    }
}

private fun httpCode(e: Throwable): Int? {
    if (e is HttpException) return e.code
    val msg = e.message.orEmpty()
    val m = Regex("HTTP\\s*(?:error\\s*)?(\\d{3})", RegexOption.IGNORE_CASE).find(msg)
    m?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
    return e.cause?.let { httpCode(it) }
}

private fun extractHost(text: String): String? {
    val quoted = Regex("\"([^\"]+)\"").find(text)?.groupValues?.get(1)
    if (!quoted.isNullOrBlank()) return quoted
    val m = Regex("Unable to resolve host\\s+([^\\s:\"]+)", RegexOption.IGNORE_CASE).find(text)
    return m?.groupValues?.get(1)
}
