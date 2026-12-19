package eu.kanade.tachiyomi

import eu.kanade.tachiyomi.BuildConfig

/**
 * Shared User-Agent string sent to tracking services.
 */
object AppUserAgent {
    val value: String = "maxlander2004/Mangetsu/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"
}
