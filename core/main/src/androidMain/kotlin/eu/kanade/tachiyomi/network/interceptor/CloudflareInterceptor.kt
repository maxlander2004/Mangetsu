package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.network.AppVisibility
import eu.kanade.tachiyomi.network.CLOUDFLARE_PAGE_STATE_JS
import eu.kanade.tachiyomi.network.CloudflareHostBreaker
import eu.kanade.tachiyomi.network.NoSolve
import eu.kanade.tachiyomi.network.CloudflareHostCircuitBreaker
import eu.kanade.tachiyomi.network.CloudflareBackgroundRequests
import eu.kanade.tachiyomi.network.CloudflareBatchMode
import eu.kanade.tachiyomi.network.CloudflareSolvePlan
import eu.kanade.tachiyomi.network.CloudflareSolveResult
import eu.kanade.tachiyomi.network.CloudflareSolveStep
import eu.kanade.tachiyomi.network.CloudflareSolverLog
import eu.kanade.tachiyomi.network.CloudflareUiSolver
import eu.kanade.tachiyomi.network.CloudflareVerification
import eu.kanade.tachiyomi.network.CloudflareVerificationQueue
import eu.kanade.tachiyomi.network.applyBrowserLikeWebViewSettings
import eu.kanade.tachiyomi.network.browserLikeUserAgent
import eu.kanade.tachiyomi.network.clientHintsForUserAgent
import eu.kanade.tachiyomi.util.system.WebViewClientCompat
import eu.kanade.tachiyomi.util.system.isOutdated
import eu.kanade.tachiyomi.util.system.toast
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import yokai.i18n.MR
import yokai.util.lang.getString

class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    defaultUserAgentProvider: () -> String,
    private val hostUserAgentStore: eu.kanade.tachiyomi.network.HostUserAgentStore? = null,
    private val uiSolver: CloudflareUiSolver? = null,
    private val enabledSourceChecker: (String) -> Boolean = { true },
    private val autoSolveDisabledChecker: (String) -> Boolean = { false },
    private val notificationsDisabledChecker: (String) -> Boolean = { false },
    private val browserLikeUaChecker: (String) -> Boolean = { true },
) : WebViewInterceptor(context, defaultUserAgentProvider) {

    private val executor = ContextCompat.getMainExecutor(context)
    private val hostLocks = ConcurrentHashMap<String, Mutex>()
    private val hiddenFailedAt = ConcurrentHashMap<String, Long>()
    private val solveLatches = ConcurrentHashMap<String, CountDownLatch>()

    init {
        runCatching { CloudflareVerification.init(context) }
    }
    private val HIDDEN_COOLDOWN_MS = 60_000L

    override fun shouldIntercept(response: Response): Boolean {
        return CloudflareChallengeDetector.isChallenge(response) ||
            CloudflareChallengeDetector.isCloudflareBlock(response)
    }

    override fun prepareRequest(request: Request): Request {
        val host = request.url.host
        val solvedUserAgent = CloudflareVerification.userAgentFor(host) ?: return request
        // Force the clearance User-Agent on every request for this host, overriding parser/request UAs.
        val builder = request.newBuilder()
            .removeHeader("X-Mangetsu-NoSolve")
            .removeHeader("User-Agent")
            .addHeader("User-Agent", solvedUserAgent)
        listOf("Sec-CH-UA", "Sec-CH-UA-Mobile", "Sec-CH-UA-Platform").forEach { builder.removeHeader(it) }
        clientHintsForUserAgent(context, solvedUserAgent).forEach { (k, v) -> builder.addHeader(k, v) }
        return builder.build()
    }

    override fun intercept(
        chain: Interceptor.Chain,
        request: Request,
        response: Response,
    ): Response {
        val host = request.url.host
        // Only enabled sources should trigger the resolver.
        if (!enabledSourceChecker(host)) {
            return response
        }
        if (CloudflareHostBreaker.isPaused(host)) {
            response.close()
            throw IOException(CloudflareHostCircuitBreaker.PAUSED_MESSAGE)
        }
        val noSolve = request.tag(NoSolve::class.java) != null || request.header("X-Mangetsu-NoSolve") == "1" || NoSolve.isActive()
        if (noSolve) {
            response.close()
            throw IOException("Cloudflare solve skipped (background)")
        }
        val call = chain.call()
        if (call.isCanceled()) {
            response.close()
            throw IOException("Canceled")
        }
        val isImage = isImageRequest(request)
        // Images never start a Cloudflare solve; they wait briefly for an in-flight solve
        // on the same host and otherwise fail fast.
                    if (isImage) {
            val existing = solveLatches[host]
            if (existing != null) {
                runCatching { existing.await(8, TimeUnit.SECONDS) }
            }
            if (CloudflareVerification.userAgentFor(host) != null) {
                response.close()
                return finishSolve(chain, request, System.currentTimeMillis())
            }
            // While a manual solve dialog is open for this host, do not start another solver;
            // let the page retry after the user finishes.
            if (CloudflareVerification.isPending(host)) {
                return response
            }
            // Only give up when this response is not a Cloudflare challenge. When an image
            // request itself receives the challenge HTML, solve it instead of keeping a blank page.
            if (!CloudflareChallengeDetector.isChallenge(response)) {
                return response
            }
        }
        val lock = hostLocks.getOrPut(host) { Mutex() }
        val requestStartedAt = System.currentTimeMillis()
        val solveLatch = CountDownLatch(1)
        solveLatches[host] = solveLatch

        return try {
            runBlocking {
                withTimeout(LOCK_WAIT_TIMEOUT_MS) {
                    lock.withLock {
                        if (call.isCanceled()) throw IOException("Canceled")
                        // A manual solve dialog is already open for this host. Do not start a
                        // second solver (hidden or manual); wait for the user to finish.
                        if (CloudflareVerification.isPending(host)) {
                            val deadline = System.currentTimeMillis() + 30_000L
                            while (System.currentTimeMillis() < deadline && !call.isCanceled()) {
                                if (CloudflareVerification.userAgentFor(host) != null) {
                                    response.close()
                                    return@withLock finishSolve(chain, request, requestStartedAt)
                                }
                                runCatching { Thread.sleep(250L) }
                            }
                            response.close()
                            throw IOException("Waiting for captcha check")
                        }
                        // Another request for this host may have just solved the challenge while this
                        // request was waiting for the host lock. Retry instead of solving again.
                        val solvedAt = CloudflareVerification.lastSolvedAt(host)
                        if (solvedAt != null && solvedAt >= requestStartedAt) {
                            response.close()
                            return@withLock finishSolve(chain, request, requestStartedAt)
                        }

                        response.close()
                        val oldCookie = cookieManager.get(request.url)
                            .firstOrNull { it.name == "cf_clearance" }
                        // Invalidate a stale persisted User-Agent before re-solving.
                        val storedUa = CloudflareVerification.userAgentFor(host)
                        if ((storedUa != null && request.header("User-Agent") == storedUa) || oldCookie != null) {
                            Logger.i { "Invalidating stale Cloudflare User-Agent for $host" }
                            CloudflareVerification.clear(host)
                        }
                        clearClearanceCookies(request.url)
                        runCatching { android.webkit.CookieManager.getInstance().flush() }

                        val startedAt = System.currentTimeMillis()
                        var lastError: Throwable? = null
                        val isImage = isImageRequest(request)
                        val foreground = AppVisibility.isForeground
                        val backgroundJob = CloudflareBackgroundRequests.isActive(host)
                        val httpCode = response.code
                        val cfMitigated = response.headers["cf-mitigated"]
                        val webViewVersion = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.versionName }
                            .getOrNull() ?: "unknown"
                        val hasUi = uiSolver != null
                        val autoDisabled = autoSolveDisabledChecker(host)
                        val browserLike = browserLikeUaChecker(host)
                        val uaMode = if (browserLike) "browser-like" else "webview"

                        var solveResult: CloudflareSolveResult = CloudflareSolveResult.REQUEST_CANCELLED
                        var step = CloudflareSolvePlan.firstStep(
                            foreground = foreground,
                            isImage = isImage,
                            autoSolveDisabled = autoDisabled,
                            hasUi = hasUi,
                            backgroundJob = backgroundJob,
                        )

                        // Fix 1: the automatic attempt is always hidden. No toast, no dialog.
                        if (step == CloudflareSolveStep.HIDDEN) {
                            val lastHiddenFail = hiddenFailedAt[host] ?: 0L
                            val onCooldown = System.currentTimeMillis() - lastHiddenFail < HIDDEN_COOLDOWN_MS
                            if (onCooldown) {
                                solveResult = CloudflareSolveResult.TIMED_OUT_AUTO
                                step = CloudflareSolvePlan.afterHiddenFailure(
                                    foreground,
                                    isImage,
                                    hasUi,
                                    blocked = false,
                                    backgroundJob = backgroundJob,
                                )
                            } else {
                                // Try each UA preset in order until one solves the challenge.
                                val store = hostUserAgentStore
                                val presets = if (store != null) {
                                    eu.kanade.tachiyomi.network.UserAgentPool.FALLBACK_ORDER
                                } else {
                                    listOf(eu.kanade.tachiyomi.network.UserAgentPreset.DEFAULT)
                                }
                                var solved = false
                                for (preset in presets) {
                                    if (call.isCanceled()) throw IOException("Canceled")
                                    val presetUa = store?.let { eu.kanade.tachiyomi.network.UserAgentPool.build(context, preset).userAgent }
                                    val hiddenStarted = System.currentTimeMillis()
                                    val hiddenResult = try {
                                        resolveWithWebView(request, call, browserLike, presetUa)
                                    } catch (e: Throwable) {
                                        if (call.isCanceled()) throw IOException("Canceled")
                                        lastError = e
                                        SolveResult(false, null, CloudflareSolveResult.TIMED_OUT_AUTO)
                                    }
                                    solveResult = hiddenResult.result
                                    CloudflareSolverLog.record(
                                        host = host,
                                        mode = "hidden",
                                        result = hiddenResult.result,
                                        durationMs = System.currentTimeMillis() - hiddenStarted,
                                        webViewVersion = webViewVersion,
                                        httpCode = httpCode,
                                        cfMitigated = cfMitigated,
                                        userAgentMode = preset.name,
                                        userAgent = hiddenResult.userAgent,
                                    )
                                    if (hiddenResult.solved) {
                                        val ua = hiddenResult.userAgent ?: presetUa
                                        if (ua != null) CloudflareVerification.recordSolved(host, ua)
                                        store?.save(host, preset)
                                        CloudflareHostBreaker.recordSuccess(host)
                                        solved = true
                                        break
                                    }
                                }
                                if (!solved && !call.isCanceled()) {
                                    hiddenFailedAt[host] = System.currentTimeMillis()
                                }
                                if (call.isCanceled()) throw IOException("Canceled")
                                if (solved) {
                                    return@withLock finishSolve(chain, request, startedAt)
                                }
                                step = CloudflareSolvePlan.afterHiddenFailure(
                                    foreground = foreground,
                                    isImage = isImage,
                                    hasUi = hasUi,
                                    blocked = solveResult == CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE,
                                    backgroundJob = backgroundJob,
                                )
                            }
                        }

                        // Background: one throttled notification per host, never a dialog.
                        if (step == CloudflareSolveStep.BACKGROUND_NOTIFICATION) {
                            if (!notificationsDisabledChecker(host)) {
                                uiSolver?.let { solver ->
                                    runCatching { solver.showVerifyNotification(request.url.toString(), host) }
                                }
                            }
                        }

                        // A batch job (for example a migration) must not stack blocking windows.
                        // Queue the host, fail this call and let the job skip the source.
                        if (step == CloudflareSolveStep.MANUAL_DIALOG && CloudflareBatchMode.isActive) {
                            CloudflareVerificationQueue.markRequired(host, request.url.toString())
                            solveResult = CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE
                            Logger.w {
                                "Cloudflare verification queued host=$host url=${request.url} " +
                                    "status=$httpCode error=${lastError.describe()}"
                            }
                        }

                        // Fix 2: the window is only for the manual step, after the hidden attempt failed.
                        if (step == CloudflareSolveStep.MANUAL_DIALOG && !CloudflareBatchMode.isActive) {
                            val solver = uiSolver
                            if (solver != null) {
                                val manualStarted = System.currentTimeMillis()
                                val result = runCatching {
                                    solver.resolve(
                                        request.url.toString(),
                                        host,
                                        MANUAL_TIMEOUT_MS,
                                        manualOnly = true,
                                        isCanceled = { call.isCanceled() },
                                    )
                                }.onFailure { lastError = it }
                                    .getOrDefault(CloudflareSolveResult.REQUEST_CANCELLED)
                                CloudflareSolverLog.record(
                                    host = host,
                                    mode = "manual",
                                    result = result,
                                    durationMs = System.currentTimeMillis() - manualStarted,
                                    webViewVersion = webViewVersion,
                                    httpCode = httpCode,
                                    cfMitigated = cfMitigated,
                                    userAgentMode = uaMode,
                                    userAgent = CloudflareVerification.userAgentFor(host),
                                )
                                if (call.isCanceled()) throw IOException("Canceled")
                                solveResult = result
                                if (result.isSolved) return@withLock finishSolve(chain, request, startedAt)
                                if (result == CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE) {
                                    throw IOException(blockedMessage(), lastError)
                                }
                                if (result == CloudflareSolveResult.USER_CANCELLED ||
                                    result == CloudflareSolveResult.REQUEST_CANCELLED
                                ) {
                                    throw IOException("Canceled", lastError)
                                }
                            }
                        }

                        // Keep the exact URL, the HTTP status and the error for a blocked source.
                        Logger.w {
                            "Cloudflare automatic check failed host=$host url=${request.url} " +
                                "status=$httpCode cfMitigated=$cfMitigated mode=$uaMode " +
                                "result=$solveResult webView=$webViewVersion " +
                                "error=${lastError.describe()}"
                        }
                        val paused = if (solveResult.countsAsFailure) {
                            CloudflareHostBreaker.recordFailure(host)
                        } else {
                            false
                        }
                        Logger.w { "Cloudflare challenge not solved for $host paused=$paused" }
                        if (paused) throw IOException(CloudflareHostCircuitBreaker.PAUSED_MESSAGE, lastError)
                        throw IOException(failureMessage(), lastError)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("Waiting for captcha check", e)
        } finally {
            solveLatch.countDown()
            solveLatches.remove(host, solveLatch)
        }
    }

    private fun blockedMessage(): String =
        context.getString(MR.strings.cloudflare_blocked_message)

    private fun failureMessage(): String =
        context.getString(MR.strings.failed_to_bypass_cloudflare) +
            " Cloudflare check not solved."

    private fun finishSolve(
        chain: Interceptor.Chain,
        request: Request,
        startedAt: Long,
    ): Response {
        val host = request.url.host
        val elapsed = System.currentTimeMillis() - startedAt
        Logger.i { "Cloudflare solved in ${elapsed}ms for $host" }
        CloudflareHostBreaker.recordSuccess(host)
        copyClearanceCookie(host)
        val solvedUserAgent = CloudflareVerification.userAgentFor(host)
        // Remove any manual Cookie header so the shared CookieJar supplies the fresh cf_clearance.
        val retryRequest = eu.kanade.tachiyomi.network.CloudflareRetry.buildRetryRequest(request, solvedUserAgent)
        val response = chain.proceed(retryRequest)
        co.touchlab.kermit.Logger.i {
            "Cloudflare post-solve request host=$host ua=${retryRequest.header("User-Agent")?.take(80)} status=${response.code} challenge=${CloudflareChallengeDetector.isChallenge(response)}"
        }
        return response
    }

    private data class SolveResult(val solved: Boolean, val userAgent: String?, val result: CloudflareSolveResult)

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveWithWebView(
        originalRequest: Request,
        call: Call,
        browserLikeUa: Boolean,
        overrideUserAgent: String? = null,
    ): SolveResult {
        val latch = CountDownLatch(1)
        val handler = Handler(Looper.getMainLooper())

        var webview: WebView? = null
        var usedUserAgent: String? = null
        var challengeFound = false
        var challengeMarkersSeen = false
        var cloudflareBypassed = false
        var consecutiveOk = 0
        var blockedDetected = false
        var interactiveDetected = false
        var isWebViewOutdated = false
        var pageFinished = false

        val origRequestUrl = originalRequest.url.toString()
        val originalUrl = origRequestUrl.toHttpUrl()
        val headers = parseHeaders(originalRequest.headers)

        executor.execute {
            try {
            val wv = createWebView(originalRequest)
            webview = wv

            // Fix 1: use the same browser-like User-Agent that the OkHttp retry will send.
            val engineUa = runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
            val ua = overrideUserAgent
                ?: (if (browserLikeUa) browserLikeUserAgent(engineUa) else engineUa)
                ?: originalRequest.header("User-Agent")
            if (!ua.isNullOrBlank()) {
                wv.settings.userAgentString = ua
            }
            if (browserLikeUa && overrideUserAgent == null) {
                applyBrowserLikeWebViewSettings(context, wv, true)
            } else if (overrideUserAgent != null && overrideUserAgent.contains("Chrome")) {
                // Keep WebView client hints in sync with pool presets when supported.
                applyBrowserLikeWebViewSettings(context, wv, false)
                val metadata = eu.kanade.tachiyomi.network.BrowserFingerprint.buildMetadataOrNull(overrideUserAgent ?: ua)
                if (metadata != null) {
                    runCatching { androidx.webkit.WebSettingsCompat.setUserAgentMetadata(wv.settings, metadata) }
                }
            }
            usedUserAgent = wv.settings.userAgentString
            co.touchlab.kermit.Logger.i { "Cloudflare hidden solve ua=${usedUserAgent?.take(80)} browserLike=$browserLikeUa" }

            // Attach the WebView to the visible activity at 1x1 px, off screen and almost
            // transparent, so JavaScript timers and rendering are not throttled.
            attachHiddenView(wv)

            fun hasClearance(): Boolean =
                cookieManager.get(originalUrl).any { it.name == "cf_clearance" }

            fun finishSolved() {
                if (cloudflareBypassed) return
                cloudflareBypassed = true
                handler.removeCallbacksAndMessages(null)
                runCatching { android.webkit.CookieManager.getInstance().flush() }
                latch.countDown()
            }

            fun finishNeedsUser() {
                if (cloudflareBypassed) return
                interactiveDetected = true
                handler.removeCallbacksAndMessages(null)
                // Drop the hidden WebView before the manual dialog opens, so the two do not overlap.
                runCatching { webview?.stopLoading() }
                runCatching { detachHiddenView(webview!!) }
                runCatching { webview?.destroy() }
                webview = null
                latch.countDown()
            }

            fun checkPage(view: WebView) {
                if (cloudflareBypassed) return
                view.evaluateJavascript(CLOUDFLARE_PAGE_STATE_JS) { raw ->
                    if (cloudflareBypassed) return@evaluateJavascript
                    val state = raw?.trim()?.trim('"') ?: ""
                    val clearance = hasClearance()
                    when {
                        state == "blocked" -> {
                            challengeMarkersSeen = true
                            blockedDetected = true
                            handler.removeCallbacksAndMessages(null)
                            latch.countDown()
                        }
                        // Fix 1: a challenge that needs a tap is not a timeout. Stop right away.
                        state == "interactive" -> finishNeedsUser()
                        state == "ok" -> {
                            // ok only counts when a clearance cookie exists, or when the page
                            // never showed challenge markers on first load (no Cloudflare page).
                            if (clearance || !challengeMarkersSeen) {
                                consecutiveOk++
                                if (consecutiveOk >= 3) {
                                    finishSolved()
                                } else if (!cloudflareBypassed) {
                                    handler.postDelayed({ if (!cloudflareBypassed) checkPage(view) }, 700L)
                                }
                            } else {
                                consecutiveOk = 0
                                // Not solved: let the circuit breaker count this attempt.
                                handler.removeCallbacksAndMessages(null)
                                latch.countDown()
                            }
                        }
                        state == "challenge" -> {
                            challengeMarkersSeen = true
                            consecutiveOk = 0
                            if (!cloudflareBypassed) {
                                handler.postDelayed({ if (!cloudflareBypassed) checkPage(view) }, 700L)
                            }
                        }
                        state == "loading" -> {
                            consecutiveOk = 0
                            if (!cloudflareBypassed) {
                                handler.postDelayed({ if (!cloudflareBypassed) checkPage(view) }, 700L)
                            }
                        }
                        else -> {
                            consecutiveOk = 0
                            if (clearance) finishSolved()
                            else if (!cloudflareBypassed) {
                                handler.postDelayed({ if (!cloudflareBypassed) checkPage(view) }, 700L)
                            }
                        }
                    }
                }
            }

            wv.webViewClient = object : WebViewClientCompat() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    co.touchlab.kermit.Logger.i { "Cloudflare hidden page started url=$url" }
                }
                override fun onPageFinished(view: WebView, url: String) {
                    pageFinished = true
                    co.touchlab.kermit.Logger.i { "Cloudflare hidden page finished url=$url title=${view.title}" }
                    view.evaluateJavascript(
                        "(function(){try{return JSON.stringify({ua:navigator.userAgent,brands:(navigator.userAgentData&&navigator.userAgentData.brands)||null,webdriver:navigator.webdriver});}catch(e){return '{}';}})();",
                    ) { raw -> co.touchlab.kermit.Logger.i { "Cloudflare hidden navigator raw=$raw" } }
                    val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                    val clearance = cookies?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("cf_clearance=") }
                    co.touchlab.kermit.Logger.i { "Cloudflare hidden cf_clearance=${clearance?.take(24) ?: "none"}" }
                    checkPage(view)
                }

                override fun onReceivedErrorCompat(
                    view: WebView,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String,
                    isMainFrame: Boolean,
                ) {
                    co.touchlab.kermit.Logger.w {
                        "Cloudflare hidden web error url=$failingUrl code=$errorCode " +
                            "description=$description mainFrame=$isMainFrame"
                    }
                    if (!isMainFrame) return
                    if (errorCode in ERROR_CODES) {
                        challengeFound = true
                        challengeMarkersSeen = true
                        // The HTTP error page may still contain a solvable challenge.
                        if (pageFinished) checkPage(view)
                    } else if (errorCode != 0) {
                        handler.removeCallbacksAndMessages(null)
                        latch.countDown()
                    }
                }
            }

            // Keep the hidden WebView awake: a paused WebView stops its timers.
            runCatching {
                wv.onResume()
                wv.resumeTimers()
            }
            // A User-Agent header would override the WebView setting and would not match
            // the User-Agent that OkHttp sends on the retry.
            val loadHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            co.touchlab.kermit.Logger.i {
                "Cloudflare hidden load url=$origRequestUrl headers=${loadHeaders.keys}"
            }
            wv.loadUrl(origRequestUrl, loadHeaders)
            } catch (e: Throwable) {
                co.touchlab.kermit.Logger.e(e) { "Cloudflare hidden solve crashed" }
                runCatching { eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordFailure(originalRequest.url.host) }
                runCatching { latch.countDown() }
            }
        }

        val finished = awaitLatch(latch, HIDDEN_TIMEOUT_MS, call)

        executor.execute {
            if (!cloudflareBypassed) {
                isWebViewOutdated = webview?.isOutdated() == true
            }
            handler.removeCallbacksAndMessages(null)
            webview?.run {
                stopLoading()
                detachHiddenView(this)
                destroy()
            }
        }

        if (call.isCanceled()) throw IOException("Canceled")

        if (!finished) {
            Logger.w { "Cloudflare hidden challenge timed out or needs a user$interactiveDetected" }
        }

        if (!cloudflareBypassed && isWebViewOutdated) {
            context.toast(MR.strings.please_update_webview, Toast.LENGTH_LONG)
        }

        val resultType = when {
            finished && cloudflareBypassed -> CloudflareSolveResult.SOLVED_AUTO
            blockedDetected -> CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE
            interactiveDetected -> CloudflareSolveResult.NEEDS_USER
            !finished -> CloudflareSolveResult.TIMED_OUT_AUTO
            else -> CloudflareSolveResult.PAGE_ERROR(0)
        }
        return SolveResult(finished && cloudflareBypassed, usedUserAgent, resultType)
    }

    private fun attachHiddenView(webView: WebView) {
        val root = AppVisibility.currentRoot as? ViewGroup ?: return
        runCatching {
            webView.layoutParams = ViewGroup.LayoutParams(1, 1)
            webView.visibility = View.VISIBLE
            webView.alpha = 0.01f
            webView.translationX = -10f
            webView.translationY = -10f
            root.addView(webView)
        }
    }

    private fun detachHiddenView(webView: WebView) {
        runCatching { (webView.parent as? ViewGroup)?.removeView(webView) }
    }

    private fun clearClearanceCookies(url: okhttp3.HttpUrl) {
        val manager = android.webkit.CookieManager.getInstance()
        val hosts = linkedSetOf(url.host, url.host.substringAfter('.', url.host))
        hosts.forEach { host ->
            val root = url.newBuilder().encodedPath("/").host(host).build()
            cookieManager.remove(root, COOKIE_NAMES, 0)
            // Also expire domain cookies such as Domain=.example.com; a host-only expiry
            // can leave the old cookie in place and cause a Cloudflare verification loop.
            runCatching {
                manager.setCookie(root.toString(), "cf_clearance=; Max-Age=0; Path=/")
                manager.setCookie(root.toString(), "cf_clearance=; Max-Age=0; Path=/; Domain=.$host")
            }
        }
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

    private fun awaitLatch(latch: CountDownLatch, timeoutMs: Long, call: Call): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (call.isCanceled()) return false
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return false
            if (latch.await(minOf(remaining, 100L), TimeUnit.MILLISECONDS)) return true
        }
    }

    private fun isImageRequest(request: Request): Boolean {
        if (request.header("Accept")?.startsWith("image/", ignoreCase = true) == true) return true
        val path = request.url.encodedPath
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }
}

private val ERROR_CODES = listOf(403, 503)
private val COOKIE_NAMES = listOf("cf_clearance")
private const val HIDDEN_TIMEOUT_MS = 20_000L
private const val MANUAL_TIMEOUT_MS = 105_000L
private const val LOCK_WAIT_TIMEOUT_MS = 150_000L

/** One line for the log: the error type and its message, or "none". */
private fun Throwable?.describe(): String =
    this?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "none"
private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
