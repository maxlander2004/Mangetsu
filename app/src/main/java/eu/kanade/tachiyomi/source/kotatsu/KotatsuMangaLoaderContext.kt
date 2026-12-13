package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import android.graphics.BitmapFactory
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.bitmap.Rect
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.webview.InterceptedRequest
import org.koitharu.kotatsu.parsers.webview.InterceptionConfig
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION")
@OptIn(org.koitharu.kotatsu.parsers.DirectParsersAccess::class)
class KotatsuMangaLoaderContext(
    private val appContext: Context,
) : MangaLoaderContext() {

    private val network: NetworkHelper = Injekt.get()

    override val httpClient: OkHttpClient
        get() = network.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            val snippet = runCatching { response.peekBody(512).string() }.getOrDefault("")
            if (response.code !in 200..299 || snippet.trimStart().startsWith("<")) {
                co.touchlab.kermit.Logger.e {
                    "Kotatsu HTTP ${response.code} ${request.url} :: ${snippet.take(200)}"
                }
            }
            response
        }.build()

    override val cookieJar: CookieJar = network.cookieJar

    override val parsers: ParsersBundle
        get() = ParsersBundleImpl

    override suspend fun evaluateJs(script: String): String? = evaluateJs("", script, 30000L)

    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? {
        val latch = CountDownLatch(1)
        val holder = arrayOf<String?>(null)
        var webView: WebView? = null
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    val wv = WebView(appContext)
                    webView = wv
                    wv.settings.javaScriptEnabled = true
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            view.evaluateJavascript(script) { result ->
                                holder[0] = result
                                latch.countDown()
                            }
                        }

                        override fun onReceivedError(
                            view: WebView,
                            errorCode: Int,
                            description: String?,
                            failingUrl: String?,
                        ) {
                            latch.countDown()
                        }
                    }
                    if (baseUrl.isNotBlank()) {
                        wv.loadUrl(baseUrl)
                    } else {
                        wv.evaluateJavascript(script) { result ->
                            holder[0] = result
                            latch.countDown()
                        }
                    }
                } catch (e: Exception) {
                    latch.countDown()
                }
            }
            latch.await(timeout, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // ignored
        } finally {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                webView?.destroy()
            }
        }
        return holder[0]
    }

    override fun getConfig(source: MangaSource): MangaSourceConfig {
        val prefs = appContext.getSharedPreferences("kotatsu_source_config", Context.MODE_PRIVATE)
        return object : MangaSourceConfig {
            override operator fun <T> get(key: ConfigKey<T>): T {
                @Suppress("UNCHECKED_CAST")
                return when (key) {
                    is ConfigKey.Domain -> prefs.getString(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.ShowSuspiciousContent -> prefs.getBoolean(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.UserAgent -> prefs.getString(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.SplitByTranslations -> prefs.getBoolean(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.PreferredImageServer -> prefs.getString(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.DisableUpdateChecking -> prefs.getBoolean(source.name + ":" + key.key, key.defaultValue) as T
                    is ConfigKey.InterceptCloudflare -> {
                        val prefKey = source.name + ":" + key.key
                        if (prefs.contains(prefKey)) {
                            prefs.getBoolean(prefKey, key.defaultValue) as T
                        } else {
                            (source.name.contains("Vortex", ignoreCase = true) || key.defaultValue) as T
                        }
                    }
                    else -> key.defaultValue
                }
            }
        }
    }

    override fun getDefaultUserAgent(): String = network.defaultUserAgent

    override fun redrawImageResponse(response: Response, redraw: (image: Bitmap) -> Bitmap): Response {
        val body = response.body ?: throw IllegalStateException("Empty image response")
        val bytes = body.bytes()
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalStateException("Failed to decode image for redraw")
        val resultBitmap = (redraw(AndroidBitmap(src)) as AndroidBitmap).bitmap
        val out = ByteArrayOutputStream()
        resultBitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        val contentType = "image/png".toMediaTypeOrNull()
        return response.newBuilder()
            .body(out.toByteArray().toResponseBody(contentType))
            .build()
    }

    override fun createBitmap(width: Int, height: Int): Bitmap =
        AndroidBitmap(android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888))

    override suspend fun interceptWebViewRequests(url: String, interceptorScript: String, timeout: Long): List<InterceptedRequest> =
        emptyList()

    override suspend fun interceptWebViewRequests(url: String, config: InterceptionConfig): List<InterceptedRequest> =
        emptyList()

    override fun getPreferredLocales(): List<Locale> = listOf(Locale.getDefault())

    class AndroidBitmap(val bitmap: android.graphics.Bitmap) : Bitmap {
        override val width: Int
            get() = bitmap.width

        override val height: Int
            get() = bitmap.height

        override fun drawBitmap(sourceBitmap: Bitmap, src: Rect, dst: Rect) {
            val canvas = android.graphics.Canvas(bitmap)
            val srcRect = android.graphics.Rect(src.left, src.top, src.right, src.bottom)
            val dstRect = android.graphics.Rect(dst.left, dst.top, dst.right, dst.bottom)
            canvas.drawBitmap((sourceBitmap as AndroidBitmap).bitmap, srcRect, dstRect, null)
        }
    }
}