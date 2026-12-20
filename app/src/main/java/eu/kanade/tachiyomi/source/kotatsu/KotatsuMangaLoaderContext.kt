package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import android.graphics.BitmapFactory
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.ParsersBundle
import eu.kanade.tachiyomi.source.bundle.ParserBundleHolder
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

    // Plain network client, as in the last known-good build. Do not rebuild a
    // client per access or add body-peeking interceptors on the request path:
    // parsers share this client, and a throwing interceptor breaks all sites.
    override val httpClient: OkHttpClient
        get() = network.client

    override val cookieJar: CookieJar = network.cookieJar

    override val parsers: ParsersBundle
        get() = ParserBundleHolder.bundle

    override suspend fun evaluateJs(script: String): String? = evaluateJs("", script, 30000L)

    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? {
        val latch = CountDownLatch(1)
        val holder = arrayOf<String?>(null)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + timeout
        var webView: WebView? = null

        mainHandler.post {
            try {
                val wv = WebView(appContext)
                webView = wv
                wv.setDefaultSettings()
                // Use the device WebView UA (not the fake Chrome/135) so it matches cookies/Cloudflare.
                runCatching { android.webkit.WebSettings.getDefaultUserAgent(appContext) }
                    .getOrNull()?.takeIf { it.isNotBlank() }?.let { wv.settings.userAgentString = it }
                runCatching { android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true) }

                var polling = false
                var done = false
                lateinit var poll: Runnable

                fun finish(result: String?) {
                    if (done) return
                    done = true
                    holder[0] = result
                    latch.countDown()
                }

                fun startPolling() {
                    if (polling || done) return
                    polling = true
                    mainHandler.postDelayed(poll, 300L)
                }

                poll = Runnable {
                    if (done) return@Runnable
                    if (System.currentTimeMillis() >= deadline) {
                        finish(null)
                        return@Runnable
                    }
                    wv.evaluateJavascript(script) { raw ->
                        val value = raw?.trim()
                        val ready = !value.isNullOrEmpty() && value != "null" && value != "\"\""
                        if (ready) {
                            finish(raw)
                        } else {
                            mainHandler.postDelayed(poll, 400L)
                        }
                    }
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        startPolling()
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: android.webkit.WebResourceRequest,
                        error: android.webkit.WebResourceError,
                    ) {
                        if (request.isForMainFrame) finish(null)
                    }
                }
                if (baseUrl.isNotBlank()) {
                    wv.loadUrl(baseUrl)
                    // Start polling even if onPageFinished is late or never arrives.
                    mainHandler.postDelayed({
                        if (!polling && !done) startPolling()
                    }, 500L)
                } else {
                    startPolling()
                }
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        try {
            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                latch.await(timeout, TimeUnit.MILLISECONDS)
            }
        } catch (e: Exception) {
            // ignored
        } finally {
            mainHandler.post {
                mainHandler.removeCallbacksAndMessages(null)
                runCatching {
                    webView?.stopLoading()
                    webView?.destroy()
                }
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
                        prefs.getBoolean(prefKey, key.defaultValue) as T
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
        interceptWebViewRequests(url, InterceptionConfig(timeoutMs = timeout, filterScript = interceptorScript))

    override suspend fun interceptWebViewRequests(url: String, config: InterceptionConfig): List<InterceptedRequest> {
        val captured = mutableListOf<InterceptedRequest>()
        val latch = CountDownLatch(1)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var webView: WebView? = null
        val maxRequests = if (config.maxRequests <= 0) 100 else config.maxRequests

        mainHandler.post {
            try {
                val wv = WebView(appContext)
                webView = wv
                wv.setDefaultSettings()
                runCatching { android.webkit.WebSettings.getDefaultUserAgent(appContext) }
                    .getOrNull()?.takeIf { it.isNotBlank() }?.let { wv.settings.userAgentString = it }
                runCatching { android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true) }

                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        config.pageScript?.let { script ->
                            view.evaluateJavascript(script, null)
                        }
                    }

                    override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                        val reqUrl = request.url.toString()
                        val matches = config.urlPattern?.containsMatchIn(reqUrl) ?: true
                        if (matches) {
                            val intercepted = org.koitharu.kotatsu.parsers.webview.InterceptedRequest(
                                url = reqUrl,
                                method = request.method ?: "GET",
                                headers = request.requestHeaders ?: emptyMap(),
                                timestamp = System.currentTimeMillis(),
                            )
                            synchronized(captured) {
                                captured.add(intercepted)
                                if (captured.size >= maxRequests) {
                                    mainHandler.post { latch.countDown() }
                                }
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                        if (request.isForMainFrame) {
                            mainHandler.post { latch.countDown() }
                        }
                    }
                }
                wv.loadUrl(url)
            } catch (e: Exception) {
                mainHandler.post { latch.countDown() }
            }
        }

        mainHandler.postDelayed({ latch.countDown() }, config.timeoutMs)
        try {
            latch.await(config.timeoutMs + 1000L, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // ignored
        } finally {
            mainHandler.post {
                mainHandler.removeCallbacksAndMessages(null)
                runCatching {
                    webView?.stopLoading()
                    webView?.destroy()
                }
            }
        }
        return synchronized(captured) { captured.toList() }
    }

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