package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Named User-Agent presets the app can rotate between for a host. The default is the device's
 * real WebView User-Agent, kept unchanged (including `; wv`). Presets 2-5 are the four Kotatsu
 * presets. Fallback order: DEFAULT -> CHROME_MOBILE -> FIREFOX_MOBILE -> CHROME_DESKTOP -> FIREFOX_DESKTOP.
 */
enum class UserAgentPreset {
    DEFAULT,
    CHROME_MOBILE,
    FIREFOX_MOBILE,
    CHROME_DESKTOP,
    FIREFOX_DESKTOP,
}

data class UserAgentEntry(
    val preset: UserAgentPreset,
    val userAgent: String,
    val clientHints: Map<String, String> = emptyMap(),
)

object UserAgentPool {

    // Single constants file for the stable versions used by the non-device presets.
    private const val CHROME_MOBILE_UA_TEMPLATE =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%d.0.0.0 Mobile Safari/537.36"
    private const val FIREFOX_MOBILE_UA =
        "Mozilla/5.0 (Android 14; Mobile; rv:132.0) Gecko/132.0 Firefox/132.0"
    private const val CHROME_DESKTOP_UA_TEMPLATE =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%d.0.0.0 Safari/537.36"
    private const val FIREFOX_DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64; rv:132.0) Gecko/20100101 Firefox/132.0"

    val FALLBACK_ORDER: List<UserAgentPreset> = listOf(
        UserAgentPreset.DEFAULT,
        UserAgentPreset.CHROME_MOBILE,
        UserAgentPreset.FIREFOX_MOBILE,
        UserAgentPreset.CHROME_DESKTOP,
        UserAgentPreset.FIREFOX_DESKTOP,
    )

    fun webViewMajorVersion(context: Context): Int {
        val pkgVersion = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        val source = pkgVersion ?: ua
        val match = Regex("(\\d+)\\.\\d+").find(source ?: "")
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 135
    }

    fun build(context: Context, preset: UserAgentPreset): UserAgentEntry {
        val major = webViewMajorVersion(context)
        val webviewUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        val defaultUa = webviewUa ?: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
        val hints = mapOf(
            "Sec-CH-UA" to "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\"",
            "Sec-CH-UA-Mobile" to "?1",
            "Sec-CH-UA-Platform" to "\"Android\"",
        )
        return when (preset) {
            UserAgentPreset.DEFAULT -> UserAgentEntry(preset, defaultUa, hints)
            UserAgentPreset.CHROME_MOBILE -> UserAgentEntry(
                preset,
                CHROME_MOBILE_UA_TEMPLATE.format(major),
                hints,
            )
            UserAgentPreset.FIREFOX_MOBILE -> UserAgentEntry(preset, FIREFOX_MOBILE_UA, emptyMap())
            UserAgentPreset.CHROME_DESKTOP -> UserAgentEntry(
                preset,
                CHROME_DESKTOP_UA_TEMPLATE.format(major),
                mapOf(
                    "Sec-CH-UA" to "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\"",
                    "Sec-CH-UA-Mobile" to "?0",
                    "Sec-CH-UA-Platform" to "\"Linux\"",
                ),
            )
            UserAgentPreset.FIREFOX_DESKTOP -> UserAgentEntry(preset, FIREFOX_DESKTOP_UA, emptyMap())
        }
    }

    /** True when the UA string is one of this device's pool presets or the plain default. */
    fun isPoolUserAgent(context: Context, ua: String?): Boolean {
        if (ua.isNullOrBlank()) return false
        return FALLBACK_ORDER.any { build(context, it).userAgent == ua } || ua == (runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull())
    }
}