package eu.kanade.tachiyomi.source

import android.widget.ImageView
import coil3.load
import coil3.request.crossfade
import eu.kanade.tachiyomi.source.online.HttpSource

/** Returns the URLs that most likely hold the site logo of [this] source, best first. */
fun Source.faviconUrls(): List<String> = faviconUrlsFor((this as? HttpSource)?.baseUrl)

/** Same as [Source.faviconUrls], for a stored base URL such as [KotatsuSourceItem.baseUrl]. */
fun faviconUrlsFor(baseUrl: String?): List<String> {
    val base = baseUrl?.trim()?.trimEnd('/').orEmpty()
    if (base.isBlank()) return emptyList()
    val host = runCatching {
        java.net.URI(if (base.contains("://")) base else "https://$base").host
    }.getOrNull()?.substringAfter("www.")?.lowercase()
    return buildList {
        add("$base/favicon.ico")
        if (!host.isNullOrBlank()) {
            add("https://www.google.com/s2/favicons?sz=128&domain=$host")
        }
    }
}

/** Loads the first URL in [urls] that returns an image; falls back to [fallbackRes] otherwise. */
fun ImageView.loadSourceIcon(urls: List<String>, fallbackRes: Int) {
    setImageResource(fallbackRes)
    loadSourceIconAt(urls, 0, fallbackRes)
}

private fun ImageView.loadSourceIconAt(urls: List<String>, index: Int, fallbackRes: Int) {
    val url = urls.getOrNull(index)
    if (url == null) {
        setImageResource(fallbackRes)
        return
    }
    load(url) {
        crossfade(false)
        listener(
            onError = { _, _ ->
                post { loadSourceIconAt(urls, index + 1, fallbackRes) }
            },
        )
    }
}