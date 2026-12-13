package eu.kanade.tachiyomi.source.kotatsu

/**
 * Turns a parser/network exception into a short, plain message suitable for a
 * toast or the reader error view. The raw exception is still logged separately.
 */
fun Throwable.toReadableMessage(): String {
    val message = message.orEmpty()
    return when {
        this is java.net.UnknownHostException ||
            this is java.net.ConnectException ||
            message.contains("Unable to resolve host", ignoreCase = true) ->
            "No internet connection"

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
            message.contains("parser", ignoreCase = true) ->
            "Site changed (parser outdated)"

        else -> detailMessage()
    }
}

/** Real error text for the log and the error view. Never just "Unknown error". */
fun Throwable.detailMessage(): String {
    val name = this::class.simpleName ?: this::class.java.name
    val text = message.orEmpty().replace('\n', ' ').trim()
    return if (text.isBlank()) name.take(160) else "$name: $text".take(160)
}