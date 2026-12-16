package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.util.system.WebViewClientCompat
import eu.kanade.tachiyomi.util.system.isOutdated
import eu.kanade.tachiyomi.util.system.toast
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import yokai.i18n.MR
import yokai.util.lang.getString

class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    defaultUserAgentProvider: () -> String,
) : WebViewInterceptor(context, defaultUserAgentProvider) {

    private val executor = ContextCompat.getMainExecutor(context)
    private val hostLocks = ConcurrentHashMap<String, Mutex>()

    override fun shouldIntercept(response: Response): Boolean {
        return CloudflareChallengeDetector.isChallenge(response)
    }

    override fun intercept(
        chain: Interceptor.Chain,
        request: Request,
        response: Response,
    ): Response {
        val host = request.url.host
        val lock = hostLocks.getOrPut(host) { Mutex() }

        return runBlocking {
            lock.withLock {
                response.close()
                cookieManager.remove(request.url, COOKIE_NAMES, 0)
                val oldCookie = cookieManager.get(request.url)
                    .firstOrNull { it.name == "cf_clearance" }

                val startedAt = System.currentTimeMillis()
                var solved = false
                var lastError: Throwable? = null
                repeat(2) { attempt ->
                    try {
                        solved = resolveWithWebView(request, oldCookie, attempt == 1)
                    } catch (e: Throwable) {
                        lastError = e
                        solved = false
                    }
                    if (solved) return@withLock finishSolve(chain, request, startedAt)
                }

                Logger.w { "Cloudflare challenge not solved for $host" }
                throw IOException(
                    context.getString(MR.strings.failed_to_bypass_cloudflare) +
                        " Cloudflare check not solved. Tap to open it in the browser.",
                    lastError,
                )
            }
        }
    }

    private fun finishSolve(
        chain: Interceptor.Chain,
        request: Request,
        startedAt: Long,
    ): Response {
        val elapsed = System.currentTimeMillis() - startedAt
        Logger.i { "Cloudflare solved in ${elapsed}ms" }
        copyClearanceCookie(request.url.host)
        return chain.proceed(request)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveWithWebView(
        originalRequest: Request,
        oldCookie: Cookie?,
        isRetry: Boolean,
    ): Boolean {
        val latch = CountDownLatch(1)

        var webview: WebView? = null
        var challengeFound = false
        var cloudflareBypassed = false
        var isWebViewOutdated = false

        val origRequestUrl = originalRequest.url.toString()
        val headers = parseHeaders(originalRequest.headers)

        executor.execute {
            webview = createWebView(originalRequest)

            webview?.webViewClient = object : WebViewClientCompat() {
                override fun onPageFinished(view: WebView, url: String) {
                    fun isCloudFlareBypassed(): Boolean {
                        return cookieManager.get(origRequestUrl.toHttpUrl())
                            .firstOrNull { it.name == "cf_clearance" }
                            .let { it != null && it != oldCookie }
                    }

                    if (isCloudFlareBypassed()) {
                        cloudflareBypassed = true
                        latch.countDown()
                    }

                    if (url == origRequestUrl && !challengeFound) {
                        latch.countDown()
                    }
                }

                override fun onReceivedErrorCompat(
                    view: WebView,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String,
                    isMainFrame: Boolean,
                ) {
                    if (isMainFrame) {
                        if (errorCode in ERROR_CODES) {
                            challengeFound = true
                        } else {
                            latch.countDown()
                        }
                    }
                }
            }

            webview?.loadUrl(origRequestUrl, headers)
        }

        val finished = latch.await(45, TimeUnit.SECONDS)

        executor.execute {
            if (!cloudflareBypassed) {
                isWebViewOutdated = webview?.isOutdated() == true
            }

            webview?.run {
                stopLoading()
                destroy()
            }
        }

        if (!finished) {
            Logger.w { "Cloudflare challenge timed out" }
        }

        if (!cloudflareBypassed && isWebViewOutdated) {
            context.toast(MR.strings.please_update_webview, Toast.LENGTH_LONG)
        }

        return finished && cloudflareBypassed
    }

    private fun copyClearanceCookie(host: String) {
        val cookie = cookieManager.get("https://$host/".toHttpUrl())
            .firstOrNull { it.name == "cf_clearance" } ?: return
        val domains = linkedSetOf(host, host.substringAfter('.', host))
        domains.forEach { domain ->
            val url = "https://$domain/".toHttpUrl()
            val maxAge = ((cookie.expiresAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            val cookieString = buildString {
                append("${cookie.name}=${cookie.value}")
                append("; Max-Age=$maxAge")
                append("; Path=${cookie.path}")
                if (cookie.secure) append("; Secure")
                if (cookie.httpOnly) append("; HttpOnly")
            }
            runCatching { cookieManager.saveFromResponse(url, listOf(okhttp3.Cookie.parse(url, cookieString)!!)) }
        }
    }
}

private val ERROR_CODES = listOf(403, 503)
private val COOKIE_NAMES = listOf("cf_clearance")
