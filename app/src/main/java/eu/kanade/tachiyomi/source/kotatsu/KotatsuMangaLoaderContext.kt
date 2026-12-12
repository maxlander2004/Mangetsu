package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Response
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.webview.InterceptedRequest
import org.koitharu.kotatsu.parsers.webview.InterceptionConfig
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

@Suppress("DEPRECATION")
@OptIn(org.koitharu.kotatsu.parsers.DirectParsersAccess::class)
class KotatsuMangaLoaderContext(
    private val appContext: Context,
) : MangaLoaderContext() {

    private val network: NetworkHelper = Injekt.get()

    override val httpClient: OkHttpClient
        get() = network.client

    override val cookieJar: CookieJar = CookieJar.NO_COOKIES

    override val parsers: ParsersBundle
        get() = ParsersBundleImpl

    override suspend fun evaluateJs(script: String): String? = evaluateJs("", script, 30000L)

    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? {
        // Best-effort JavaScript evaluation using a WebView on the main thread.
        // Returns null on any failure so callers fall back to their default behaviour.
        return try {
            val latch = java.util.concurrent.CountDownLatch(1)
            val holder = arrayOf<String?>(null)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    val webView = android.webkit.WebView(appContext)
                    webView.settings.javaScriptEnabled = true
                    webView.evaluateJavascript(script) { result ->
                        holder[0] = result
                        latch.countDown()
                    }
                } catch (e: Exception) {
                    latch.countDown()
                }
            }
            latch.await(timeout, java.util.concurrent.TimeUnit.MILLISECONDS)
            holder[0]
        } catch (e: Exception) {
            null
        }
    }

    override fun getConfig(source: MangaSource): MangaSourceConfig = object : MangaSourceConfig {
        override operator fun <T> get(key: ConfigKey<T>): T = key.defaultValue
    }

    override fun getDefaultUserAgent(): String = network.defaultUserAgent

    override fun redrawImageResponse(response: Response, redraw: (image: Bitmap) -> Bitmap): Response = response

    override fun createBitmap(width: Int, height: Int): Bitmap =
        throw UnsupportedOperationException("Bitmap creation not supported")

    override suspend fun interceptWebViewRequests(url: String, interceptorScript: String, timeout: Long): List<InterceptedRequest> =
        emptyList()

    override suspend fun interceptWebViewRequests(url: String, config: InterceptionConfig): List<InterceptedRequest> =
        emptyList()

    override fun getPreferredLocales(): List<Locale> = listOf(Locale.getDefault())
}
