package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.online.HttpSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

fun userAgentFor(source: HttpSource?): String {
    val userAgent = source?.headers?.get("User-Agent")
    return if (userAgent.isNullOrBlank()) {
        Injekt.get<NetworkHelper>().defaultUserAgent
    } else {
        userAgent
    }
}