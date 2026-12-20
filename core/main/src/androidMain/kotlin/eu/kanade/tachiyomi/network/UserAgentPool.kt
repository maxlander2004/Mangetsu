package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Named User-Agent presets the app can rotate between for a host, mirroring what Kotatsu
 * offers. Each preset keeps its client hints consistent with the UA string.
 */
enum class UserAgentPreset {
    WEBVIEW_NATIVE,
    CHROME_MOBILE,
    CHROME_DESKTOP,
    FIREFOX_MOBILE,
    FIREFOX_DESKTOP,
    PARSER_DEFAULT,
}

data class UserAgentEntry(
    val preset: UserAgentPreset,
    val userAgent: String,
    val clientHints: Map<String, String> = emptyMap(),
)

object UserAgentPool {

    private const val FIREFOX_MOBILE_UA =
        "Mozilla/5.0 (Android 14; Mobile; rv:132.0) Gecko/132.0 Firefox/132.0"
    private const val FIREFOX_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:132.0) Gecko/20100101 Firefox/132.0"

    fun webViewMajorVersion(context: Context): Int {
        val pkgVersion = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        val source = pkgVersion ?: ua
        val match = Regex("(\\d+)\\.\\d+").find(source ?: "")
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 135
    }

    fun build(context: Context, preset: UserAgentPreset, parserUa: String? = null): UserAgentEntry {
        val major = webViewMajorVersion(context)
        val webviewUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        val nativeUa = browserLikeUserAgent(webviewUa) ?: webviewUa
        return when (preset) {
            UserAgentPreset.WEBVIEW_NATIVE -> UserAgentEntry(
                preset,
                nativeUa ?: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36",
                emptyMap(),
            )
            UserAgentPreset.CHROME_MOBILE -> {
                val ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
                UserAgentEntry(
                    preset, ua,
                    mapOf(
                        "Sec-CH-UA" to "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\"",
                        "Sec-CH-UA-Mobile" to "?1",
                        "Sec-CH-UA-Platform" to "\"Android\"",
                    ),
                )
            }
            UserAgentPreset.CHROME_DESKTOP -> {
                val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
                UserAgentEntry(
                    preset, ua,
                    mapOf(
                        "Sec-CH-UA" to "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not-A.Brand\";v=\"99\"",
                        "Sec-CH-UA-Mobile" to "?0",
                        "Sec-CH-UA-Platform" to "\"Windows\"",
                    ),
                )
            }
            UserAgentPreset.FIREFOX_MOBILE -> UserAgentEntry(preset, FIREFOX_MOBILE_UA, emptyMap())
            UserAgentPreset.FIREFOX_DESKTOP -> UserAgentEntry(preset, FIREFOX_DESKTOP_UA, emptyMap())
            UserAgentPreset.PARSER_DEFAULT -> UserAgentEntry(preset, parserUa ?: nativeUa ?: "", emptyMap())
        }
    }
}