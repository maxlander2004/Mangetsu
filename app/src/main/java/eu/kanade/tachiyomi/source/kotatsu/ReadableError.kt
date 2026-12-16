package eu.kanade.tachiyomi.source.kotatsu

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Returns true when the device currently has an internet-capable network. */
fun isNetworkAvailable(context: Context?): Boolean {
    val appContext = context?.applicationContext
    val cm = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: runCatching { Injekt.get<Application>() }.getOrNull()
            ?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/**
 * Turns a parser/network exception into a short, plain message suitable for a
 * toast or the reader error view. The raw exception is still logged separately.
 */
fun Throwable.toReadableMessage(): String {
    val message = message.orEmpty()
    val isHostResolution = this is java.net.UnknownHostException ||
        message.contains("Unable to resolve host", ignoreCase = true)

    if (isHostResolution) {
        if (!isNetworkAvailable(runCatching { Injekt.get<Application>() }.getOrNull())) {
            return "No internet connection"
        }
        val host = extractHost(message) ?: extractHost(cause?.message.orEmpty())
        return if (host != null) {
            "$host could not be found. This source may be closed or has moved."
        } else {
            "Host could not be found. This source may be closed or has moved."
        }
    }

    return when {
        this is java.net.ConnectException -> "No internet connection"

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
    return if (text.isBlank()) name.take(160) else "$name: $text".take(160)
}

private fun extractHost(text: String): String? {
    val quoted = Regex("\"([^\"]+)\"").find(text)?.groupValues?.get(1)
    if (!quoted.isNullOrBlank()) return quoted
    val m = Regex("Unable to resolve host\\s+([^\\s:\"]+)", RegexOption.IGNORE_CASE).find(text)
    return m?.groupValues?.get(1)
}