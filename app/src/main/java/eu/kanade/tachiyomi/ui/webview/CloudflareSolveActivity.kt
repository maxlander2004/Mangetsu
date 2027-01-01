package eu.kanade.tachiyomi.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import eu.kanade.tachiyomi.data.preference.CloudflareSolvePrefs
import okhttp3.HttpUrl.Companion.toHttpUrl
import eu.kanade.tachiyomi.databinding.ActivityCloudflareSolveBinding
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.network.AppVisibility
import eu.kanade.tachiyomi.network.CLOUDFLARE_DESKTOP_USER_AGENT
import eu.kanade.tachiyomi.network.CLOUDFLARE_PAGE_STATE_JS
import eu.kanade.tachiyomi.network.CloudflareHostState
import eu.kanade.tachiyomi.network.CloudflareSolveResult
import eu.kanade.tachiyomi.network.CloudflareUiSolver
import eu.kanade.tachiyomi.network.CloudflareVerification
import eu.kanade.tachiyomi.network.UserAgentPool
import eu.kanade.tachiyomi.network.browserLikeUserAgent
import eu.kanade.tachiyomi.util.system.WebViewClientCompat
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import org.json.JSONObject
import org.json.JSONTokener
import yokai.i18n.MR
import yokai.util.lang.getString

/**
 * Manual step of the Cloudflare solver.
 *
 * The automatic attempt runs hidden in the network layer. This screen opens only when that
 * attempt failed, and only for a check the user started. It is always a translucent, lightly
 * dimmed window with only the Turnstile box floating in the middle, so the app behind stays
 * visible. There is no full-screen page.
 */
class CloudflareSolveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCloudflareSolveBinding
    private val handler = Handler(Looper.getMainLooper())

    private var overlayStyle = true
    private var completed = false
    private var checking = false
    private var blockedDetected = false
    private var bannerShown = false
    private var limitReached = false
    private var measuring = false
    private var widgetSeen = false
    private var pageFinishedAt = 0L

    private var targetUrl: String = ""
    private var host: String = ""
    private var webViewUserAgent: String = ""
    private var okProbeCount: Int = 0
    private var oldClearanceCookie: String? = null
    private val challengeCounter = CloudflareChallengeCounter()

    private val manualTimeoutRunnable = Runnable {
        if (!completed) timeoutVerification()
    }

    /** Shows the small action banner after 60 s without success (overlay) or 20 s (legacy). */
    private val bannerRunnable = Runnable {
        if (!completed) showBanner()
    }

    /** Subtle "Tap the box to continue" hint after 10 s without a tap. Only in overlay mode. */
    private val hintRunnable = Runnable {
        if (completed || !overlayStyle) return@Runnable
        if (challengeCounter.touched || bannerShown) return@Runnable
        binding.hint.visibility = View.VISIBLE
    }

    private var webViewRevealed = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (completed) return
            checkState()
            if (overlayStyle) isolateWidget()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Use the original full manual check page.
        overlayStyle = false

        targetUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        host = intent.getStringExtra(EXTRA_HOST).orEmpty()
        if (targetUrl.isBlank() || host.isBlank()) {
            finish()
            return
        }
        oldClearanceCookie = clearanceCookie(CookieManager.getInstance().getCookie(targetUrl))
        // The result was already saved before the dialog was recreated, so there is nothing
        // left to resume. This also covers a process restart after a solved challenge.
        if (savedInstanceState?.getBoolean(STATE_COMPLETED, false) == true) {
            completed = true
            finish()
            return
        }
        co.touchlab.kermit.Logger.i { "Cloudflare manual solve start host=$host overlay=$overlayStyle" }

        binding = ActivityCloudflareSolveBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (overlayStyle) {
            applyOverlayChrome()
        } else {
            applyLegacyChrome()
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    cancelVerification()
                }
            },
        )

        webViewUserAgent = resolveUserAgent(desktop = false)
        binding.webView.settings.userAgentString = webViewUserAgent
        applyWebViewMetadata(desktop = false)
        co.touchlab.kermit.Logger.i {
            "Cloudflare manual solve ua=${webViewUserAgent.take(80)}"
        }

        setupWebView()

        handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
        handler.postDelayed(bannerRunnable, if (overlayStyle) ACTIONS_DELAY_MS else LEGACY_ACTIONS_DELAY_MS)
        handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        if (overlayStyle) handler.postDelayed(hintRunnable, HINT_DELAY_MS)
        // Start from a clean challenge state, as Yokai does.
        clearClearance()
        binding.webView.loadUrl(targetUrl)

        runCatching { overridePendingTransition(android.R.anim.fade_in, 0) }
    }

    /** Translucent, edge-to-edge, centered card. The app behind stays visible. */
    private fun applyOverlayChrome() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        runCatching {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        binding.root.setBackgroundColor(Color.TRANSPARENT)
        binding.manualBar.visibility = View.GONE
        binding.hint.visibility = View.GONE
        // Hardware layer keeps the WebView rendering with a transparent background.
        // Software layer plus an alpha fade produced a solid black sheet on some phones.
        binding.webView.alpha = 0f

        // Small centered box that wraps only the Turnstile widget. The box has no dark
        // fill, so the app behind stays visible. The size is set again to the measured
        // widget size as soon as the widget appears.
        val cardParams = binding.card.layoutParams as LinearLayout.LayoutParams
        cardParams.width = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 300f, resources.displayMetrics).toInt()
        cardParams.height = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 80f, resources.displayMetrics).toInt()
        cardParams.setMargins(0, 0, 0, 0)
        binding.card.layoutParams = cardParams
        binding.card.background = null
        binding.centerBox.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER,
        )
        binding.webView.setBackgroundColor(Color.TRANSPARENT)
        binding.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    /**
     * Sizes the box to the measured widget, so the full box is visible and nothing is cut off.
     * The width is clamped to the screen width with a small margin.
     */
    private fun resizeCardToWidget(widthCss: Double, heightCss: Double) {
        if (widthCss <= 0.0 || heightCss <= 0.0) return
        val dm = resources.displayMetrics
        val density = dm.density
        val pad = 4f * density
        val maxWidth = (dm.widthPixels - 12f * density).coerceAtLeast(120f * density)
        val maxHeight = 240f * density
        val width = (widthCss.toFloat() * density + 2f * pad).toInt()
            .coerceIn((100f * density).toInt(), maxWidth.toInt())
        val height = (heightCss.toFloat() * density + 2f * pad).toInt()
            .coerceIn((48f * density).toInt(), maxHeight.toInt())
        val params = binding.card.layoutParams as LinearLayout.LayoutParams
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            binding.card.layoutParams = params
        }
    }

    /** Fades the WebView in. The dim scrim is visible from the first frame. */
    private fun revealWebView() {
        if (completed || webViewRevealed) return
        webViewRevealed = true
        binding.webView.animate().alpha(1f).setDuration(180L).start()
    }

    /** Kill switch OFF: the old opaque full-screen page with the top bar. */
    private fun applyLegacyChrome() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val bg = resolveThemeBackground()
        window.setBackgroundDrawable(ColorDrawable(bg))
        binding.root.setBackgroundColor(bg)
        binding.manualBar.visibility = View.VISIBLE
        binding.manualText.text = host
        binding.manualCloseButton.text = "X"
        binding.manualCloseButton.setOnClickListener { cancelVerification() }
        binding.hint.visibility = View.GONE
        binding.manualActions.visibility = View.VISIBLE
        binding.reloadButton.text = "Reload"
        binding.reloadButton.setOnClickListener { restartPage(desktop = false) }
        binding.desktopButton.text = "Desktop mode"
        binding.desktopButton.setOnClickListener { restartPage(desktop = true) }
        binding.browserButton.text = "Open in browser"
        binding.browserButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl)))
            }
        }
        binding.cancelButton.text = "Cancel"
        binding.cancelButton.setOnClickListener { cancelVerification() }

        val cardParams = binding.card.layoutParams as LinearLayout.LayoutParams
        cardParams.width = ViewGroup.LayoutParams.MATCH_PARENT
        cardParams.height = ViewGroup.LayoutParams.MATCH_PARENT
        cardParams.setMargins(0, 0, 0, 0)
        binding.card.layoutParams = cardParams
        binding.centerBox.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    private fun resolveThemeBackground(): Int {
        val value = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.colorBackground, value, true)) {
            if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
        } else {
            Color.BLACK
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.apply {
            setDefaultSettings()
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            // The Turnstile widget needs JavaScript and DOM storage.
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            // Transparent in overlay mode so only the challenge widget is visible and the app
            // behind stays see-through; opaque in legacy mode.
            setBackgroundColor(if (overlayStyle) Color.TRANSPARENT else Color.WHITE)
            setOnTouchListener { _, _ ->
                challengeCounter.markTouched()
                binding.hint.visibility = View.GONE
                // Keep the manual box alive while the user is tapping.
                handler.removeCallbacks(manualTimeoutRunnable)
                handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
                false
            }
            webViewClient = object : WebViewClientCompat() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    co.touchlab.kermit.Logger.i { "Cloudflare manual page started host=$host url=$url" }
                    val rayId = runCatching { url.substringAfter("ray=", "").substringBefore("&") }.getOrNull()
                    challengeCounter.onNavigation(rayId, url, System.currentTimeMillis())
                    co.touchlab.kermit.Logger.i {
                        "Cloudflare manual cycle=${challengeCounter.cycles} reason=navigation " +
                            "seconds=${challengeCounter.secondsOnPage()} touched=${challengeCounter.touched}"
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    co.touchlab.kermit.Logger.i {
                        "Cloudflare manual page finished host=$host url=$url title=${view.title}"
                    }
                    view.evaluateJavascript(
                        "(function(){try{return JSON.stringify({ua:navigator.userAgent,brands:(navigator.userAgentData&&navigator.userAgentData.brands)||null,webdriver:navigator.webdriver});}catch(e){return '{}';}})();",
                    ) { raw -> co.touchlab.kermit.Logger.i { "Cloudflare manual navigator host=$host raw=$raw" } }
                    val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                    val clearance = cookies?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("cf_clearance=") }
                    co.touchlab.kermit.Logger.i { "Cloudflare manual cf_clearance host=$host value=${clearance?.take(24) ?: "none"}" }
                    if (overlayStyle) {
                        view.evaluateJavascript(ISOLATE_WIDGET_JS, null)
                        handler.postDelayed({ isolateWidget() }, 200)
                        handler.postDelayed({ isolateWidget() }, 800)
                    }
                    pageFinishedAt = System.currentTimeMillis()
                    checkState()
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    super.onPageCommitVisible(view, url)
                    if (overlayStyle) {
                        view.evaluateJavascript(ISOLATE_WIDGET_JS, null)
                    }
                }

                override fun onReceivedErrorCompat(
                    view: WebView,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String,
                    isMainFrame: Boolean,
                ) {
                    if (!isMainFrame) return
                    // Keep the exact URL, the HTTP status and the WebResourceError.
                    co.touchlab.kermit.Logger.w {
                        "Cloudflare manual web error host=$host url=$failingUrl " +
                            "code=$errorCode description=$description"
                    }
                }
            }
        }
    }

    /** Same User-Agent as the hidden solver: browser-like when the per-source switch is ON. */
    private fun resolveUserAgent(desktop: Boolean): String {
        if (desktop) return CLOUDFLARE_DESKTOP_USER_AGENT
        val engineUa = runCatching { WebSettings.getDefaultUserAgent(this) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: ""
        val browserLike = CloudflareSolvePrefs.browserLikeUserAgent(this, host)
        val ua = if (browserLike) browserLikeUserAgent(engineUa) else engineUa
        return ua?.takeIf { it.isNotBlank() } ?: engineUa
    }

    /**
     * Hides everything except the Turnstile widget and centers it. Runs the same way on the
     * "Performing security verification" page and on the classic "Just a moment..." page.
     * Only when no widget exists at all (for example an image captcha) does the whole page
     * stay visible as a fallback.
     */
    private fun isolateWidget() {
        if (completed || measuring) return
        val view = binding.webView
        measuring = true
        view.evaluateJavascript(ISOLATE_WIDGET_JS) { raw ->
            measuring = false
            if (completed) return@evaluateJavascript
            val json = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return@evaluateJavascript
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return@evaluateJavascript
            if (obj.optBoolean("turnstile", false)) {
                widgetSeen = true
                resizeCardToWidget(obj.optDouble("w", 300.0), obj.optDouble("h", 65.0))
                revealWebView()
            }
            // Never fall back to the full page. If no widget is found yet, keep the WebView
            // hidden and let the next poll try again.
        }
    }

    private fun restartPage(desktop: Boolean) {
        if (completed) return
        okProbeCount = 0
        bannerShown = false
        limitReached = false
        challengeCounter.reset()
        binding.manualActions.visibility = View.GONE
        binding.hint.visibility = View.GONE
        webViewUserAgent = resolveUserAgent(desktop)
        binding.webView.settings.userAgentString = webViewUserAgent
        applyWebViewMetadata(desktop)
        handler.removeCallbacks(manualTimeoutRunnable)
        handler.removeCallbacks(bannerRunnable)
        handler.removeCallbacks(hintRunnable)
        handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
        handler.postDelayed(bannerRunnable, if (overlayStyle) ACTIONS_DELAY_MS else LEGACY_ACTIONS_DELAY_MS)
        if (overlayStyle) handler.postDelayed(hintRunnable, HINT_DELAY_MS)
        clearClearance()
        webViewRevealed = false
        if (overlayStyle) binding.webView.setBackgroundColor(Color.TRANSPARENT)
        binding.webView.alpha = if (overlayStyle) 0f else 1f
        binding.webView.loadUrl(targetUrl)
    }

    private fun checkState() {
        if (completed || checking) return
        checking = true
        binding.webView.evaluateJavascript(CLOUDFLARE_PAGE_STATE_JS) { raw ->
            checking = false
            if (completed) return@evaluateJavascript
            val state = raw?.trim()?.trim('"') ?: ""
            when {
                state == "blocked" -> {
                    okProbeCount = 0
                    blockedDetected = true
                    showBanner()
                }
                state == "ok" -> {
                    val clearance = clearanceCookie(runCatching { CookieManager.getInstance().getCookie(binding.webView.url) }.getOrNull())
                    if (clearance != null && clearance != oldClearanceCookie) {
                        succeed()
                    } else {
                        okProbeCount++
                        if (okProbeCount >= 3 && clearance != null) succeed()
                    }
                }
                state == "challenge" || state == "loading" || state == "interactive" -> {
                    okProbeCount = 0
                    val clearance = clearanceCookie(runCatching { CookieManager.getInstance().getCookie(binding.webView.url) }.getOrNull())
                    if (clearance != null && clearance != oldClearanceCookie) {
                        succeed()
                        return@evaluateJavascript
                    }
                    // Cycles are counted only on real navigations (see onPageStarted),
                    // never on a poll. A box that just waits for a tap stays at its count.
                    if (state == "challenge") {
                        handleRepeatedChallenge()
                    }
                }
                else -> {
                    okProbeCount = 0
                }
            }
        }
    }

    private fun handleRepeatedChallenge() {
        if (challengeCounter.cycles < MAX_CYCLES) return
        if (!limitReached) {
            limitReached = true
            co.touchlab.kermit.Logger.w {
                "Cloudflare manual repeated challenge host=$host cycles=${challengeCounter.cycles}"
            }
            // Allowed only after 5 real cycles, never before.
            CloudflareSolvePrefs.flipBrowserLikeUserAgent(this, host)
            runCatching { eu.kanade.tachiyomi.network.CloudflareHostBreaker.pause(host) }
        }
        showBanner()
    }

    /** Small non-blocking banner. Never a dialog over the page; the box stays visible. */
    private fun showBanner() {
        if (completed || bannerShown) return
        bannerShown = true
        binding.hint.visibility = View.GONE
        binding.manualActions.visibility = View.VISIBLE
        binding.reloadButton.text = "Reload"
        binding.reloadButton.setOnClickListener { restartPage(desktop = false) }
        binding.desktopButton.text = "Desktop mode"
        binding.desktopButton.setOnClickListener { restartPage(desktop = true) }
        binding.browserButton.text = "Open in browser"
        binding.browserButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl)))
            }
        }
        binding.cancelButton.text = "Cancel"
        binding.cancelButton.setOnClickListener { cancelVerification() }
    }

    private fun finishCanceled() {
        if (isFinishing) return
        CloudflareHostState.markNeedsCheck(host)
        CloudflareVerification.complete(
            host,
            if (blockedDetected) CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE else CloudflareSolveResult.USER_CANCELLED,
        )
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun succeed() {
        if (completed) return
        completed = true
        co.touchlab.kermit.Logger.i { "Cloudflare manual solve success host=$host" }
        handler.removeCallbacksAndMessages(null)
        runCatching { CookieManager.getInstance().flush() }
        CloudflareVerification.recordSolved(host, binding.webView.settings.userAgentString ?: webViewUserAgent)
        eu.kanade.tachiyomi.network.CloudflareHostState.clearNeedsCheck(host)
        eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordSuccess(host)
        // Resume the waiting network request right away. The box stays visible for a short
        // moment so the user sees it turn green, then the overlay fades out.
        CloudflareVerification.complete(host, CloudflareSolveResult.SOLVED_MANUAL)
        setResult(RESULT_OK)
        binding.hint.visibility = View.GONE
        binding.manualActions.visibility = View.GONE
        handler.postDelayed({ finishWithFade() }, GREEN_HOLD_MS)
    }

    private fun finishWithFade() {
        if (isFinishing) return
        finish()
        runCatching { overridePendingTransition(0, android.R.anim.fade_out) }
    }

    private fun cancelVerification() {
        if (completed) return
        completed = true
        handler.removeCallbacksAndMessages(null)
        CloudflareHostState.markNeedsCheck(host)
        CloudflareVerification.complete(
            host,
            if (blockedDetected) CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE else CloudflareSolveResult.USER_CANCELLED,
        )
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun timeoutVerification() {
        if (completed) return
        completed = true
        handler.removeCallbacksAndMessages(null)
        CloudflareVerification.complete(
            host,
            if (blockedDetected) CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE else CloudflareSolveResult.TIMED_OUT_MANUAL,
        )
        setResult(RESULT_CANCELED)
        finish()
    }

    /** Copies the WebView cookies for the host and its parent domain into the OkHttp jar. */
    private fun syncCookiesWithJar() {
        val url = binding.webView.url ?: targetUrl
        val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return
        val manager = CookieManager.getInstance()
        val jar = AndroidCookieJar()
        val domains = linkedSetOf(parsed.host, parsed.host.substringAfter('.', parsed.host))
        domains.forEach { domain ->
            val domainUrl = parsed.newBuilder().host(domain).encodedPath("/").build()
            val raw = runCatching { manager.getCookie(domainUrl.toString()) }.getOrNull() ?: return@forEach
            val cookies = raw.split(";").mapNotNull { okhttp3.Cookie.parse(domainUrl, it) }
            if (cookies.isNotEmpty()) {
                jar.saveFromResponse(domainUrl, cookies)
            }
        }
        runCatching { manager.flush() }
    }

    private fun clearanceCookie(raw: String?): String? {
        return raw?.split(";")?.map { it.trim() }
            ?.firstOrNull { it.startsWith("cf_clearance=") }
            ?.substringAfter("=", "")
            ?.takeIf { it.isNotBlank() }
    }

    private fun clearClearance() {
        runCatching {
            val manager = CookieManager.getInstance()
            // Clear challenge cookies so Cloudflare serves a fresh challenge page (with the
            // interactive widget) instead of a cached "Verifying..." interstitial.
            listOf("cf_clearance", "__cf_bm", "cf_chl_2", "cf_chl_prog", "cf_chl_rc_ni", "cf_chl_rc_m").forEach { name ->
                manager.setCookie(targetUrl, "$name=; Max-Age=0; Path=/")
                manager.setCookie(targetUrl, "$name=; Max-Age=0; Path=/; Domain=.$host")
            }
            manager.flush()
        }
    }

    private fun applyWebViewMetadata(desktop: Boolean) {
        if (desktop) return
        val browserLike = CloudflareSolvePrefs.browserLikeUserAgent(this, host)
        if (!browserLike) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val metadata = eu.kanade.tachiyomi.network.BrowserFingerprint.buildMetadataOrNull(webViewUserAgent)
        if (metadata != null) {
            runCatching { WebSettingsCompat.setUserAgentMetadata(binding.webView.settings, metadata) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_COMPLETED, completed)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        // A configuration change-only destroy must not cancel the pending network request;
        // the recreated activity keeps solving for the same waiter.
        if (!completed && !isChangingConfigurations) {
            CloudflareVerification.complete(
                host,
                if (blockedDetected) CloudflareSolveResult.BLOCKED_BY_CLOUDFLARE else CloudflareSolveResult.REQUEST_CANCELLED,
            )
        }
        runCatching {
            binding.webView.stopLoading()
            binding.webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "cloudflare_url"
        private const val EXTRA_HOST = "cloudflare_host"
        private const val EXTRA_MANUAL_ONLY = "manual_only"
        private const val MANUAL_TIMEOUT_MS = 120_000L
        private const val ACTIONS_DELAY_MS = 20_000L
        private const val LEGACY_ACTIONS_DELAY_MS = 20_000L
        private const val HINT_DELAY_MS = 8_000L
        private const val POLL_INTERVAL_MS = 900L
        private const val GREEN_HOLD_MS = 600L
        private const val MAX_CYCLES = 5
        private const val STATE_COMPLETED = "state_completed"

        /**
         * Keeps only the real Turnstile widget visible and centers it on a transparent page.
         * Page containers (headings, paragraphs, Ray ID, footer) are never picked; all page
         * text is hidden with visibility, while the widget chain stays visible. Returns the
         * measured widget size after any shrink-to-fit scale, so the activity can size the
         * box to show the whole widget. Safe to call again and again.
         */
        private const val ISOLATE_WIDGET_JS = """(function(){
  try {
    var id = 'mangetsu-cf-style';
    var st = document.getElementById(id);
    if (!st) { st = document.createElement('style'); st.id = id; (document.head || document.documentElement).appendChild(st); }
    st.textContent =
      'html,body{background:transparent!important;margin:0!important;padding:0!important;}' +
      'body{display:block!important;min-height:0!important;overflow:hidden!important;}' +
      'body.mangetsu-cf-isolated,body.mangetsu-cf-isolated *{visibility:hidden!important;' +
      'background:transparent!important;box-shadow:none!important;}' +
      'body.mangetsu-cf-isolated .mangetsu-cf-chain,body.mangetsu-cf-isolated .mangetsu-cf-chain *{' +
      'visibility:visible!important;}' +
      '.mangetsu-cf-anchor{position:fixed!important;left:50%!important;top:50%!important;' +
      'transform:translate(-50%,-50%)!important;margin:0!important;padding:0!important;' +
      'background:transparent!important;box-shadow:none!important;border:0!important;' +
      'width:auto!important;height:auto!important;max-width:none!important;' +
      'z-index:2147483647!important;}';
    function visible(e){ if(!e) return false; var r = e.getBoundingClientRect(); return r.width > 4 && r.height > 4; }
    function pick(){
      var sel = ['iframe[src*="challenges.cloudflare.com"]', 'iframe[title*="Turnstile"]',
                 'iframe[title*="challenge"]', 'div.cf-turnstile', '.cf-turnstile',
                 '#turnstile-wrapper'];
      for (var i = 0; i < sel.length; i++) {
        var list = document.querySelectorAll(sel[i]);
        for (var j = 0; j < list.length; j++) { if (visible(list[j])) return list[j]; }
      }
      return null;
    }
    var el = pick();
    if (!el) return JSON.stringify({turnstile:false});
    // Clear marks from the previous pass, since the page may redraw after a tap.
    var marked = document.querySelectorAll('.mangetsu-cf-chain,.mangetsu-cf-anchor');
    for (var m = 0; m < marked.length; m++) {
      marked[m].classList.remove('mangetsu-cf-chain','mangetsu-cf-anchor');
      marked[m].style.removeProperty('transform');
      marked[m].style.removeProperty('transform-origin');
    }
    document.body.classList.remove('mangetsu-cf-isolated');
    // Mark the widget and every ancestor up to body as the visible chain.
    var anchor = el;
    var node = el;
    while (node && node !== document.body && node !== document.documentElement) {
      node.classList.add('mangetsu-cf-chain');
      node.style.background = 'transparent';
      node.style.backgroundColor = 'transparent';
      node = node.parentElement;
    }
    while (anchor.parentElement && anchor.parentElement !== document.body &&
           anchor.parentElement !== document.documentElement) { anchor = anchor.parentElement; }
    document.documentElement.style.background = 'transparent';
    document.body.style.background = 'transparent';
    document.body.style.backgroundColor = 'transparent';
    document.body.classList.add('mangetsu-cf-isolated');
    anchor.classList.add('mangetsu-cf-anchor');
    // Shrink to fit when the screen is narrower than the widget box.
    var r = el.getBoundingClientRect();
    var availW = Math.max(100, (window.innerWidth || 320) - 12);
    var availH = 232;
    var scale = Math.min(1, availW / Math.max(1, r.width), availH / Math.max(1, r.height));
    if (scale < 0.999) {
      anchor.style.setProperty('transform', 'translate(-50%,-50%) scale(' + scale.toFixed(4) + ')', 'important');
      anchor.style.setProperty('transform-origin', 'center center', 'important');
      r = el.getBoundingClientRect();
    }
    return JSON.stringify({turnstile:true, w: r.width, h: r.height});
  } catch (e) { return JSON.stringify({turnstile:false}); }
})()"""


        fun newIntent(context: Context, url: String, host: String, manualOnly: Boolean = true): Intent =
            Intent(context, CloudflareSolveActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_HOST, host)
                putExtra(EXTRA_MANUAL_ONLY, manualOnly)
            }
    }
}

class AndroidCloudflareUiSolver(private val app: Context) : CloudflareUiSolver {

    override fun canShowUi(): Boolean = AppVisibility.isForeground

    override fun resolve(
        url: String,
        host: String,
        timeoutMs: Long,
        manualOnly: Boolean,
        isCanceled: () -> Boolean,
    ): CloudflareSolveResult {
        val prefs = app.getSharedPreferences("cloudflare_dialog_cancel", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val pausedUntil = prefs.getLong("paused_$host", 0L)
        if (pausedUntil > now) {
            return CloudflareSolveResult.USER_CANCELLED
        }
        // A host that still needs a check (user closed it unsolved) stays quiet until reopened.
        if (CloudflareHostState.needsCheck(host)) {
            return CloudflareSolveResult.USER_CANCELLED
        }
        // Never show the check page more than once per source visit.
        if (!CloudflareHostState.markShownThisVisit(host)) {
            return CloudflareSolveResult.USER_CANCELLED
        }
        val waiter = CloudflareVerification.begin(host)
        return try {
            // When the app is in the foreground, start from the current Activity so the screen
            // behind the dim is really the app (as in Tachiyomi). Only use NEW_TASK in the
            // background, where an Activity context is not available.
            val foregroundContext = if (AppVisibility.isForeground) {
                AppVisibility.currentRoot?.context?.takeIf { it !is android.app.Application }
            } else {
                null
            }
            val intent = CloudflareSolveActivity.newIntent(
                foregroundContext ?: app,
                url,
                host,
                manualOnly = true,
            )
            if (foregroundContext == null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            (foregroundContext ?: app).startActivity(intent)
            val result = CloudflareVerification.await(host, waiter, timeoutMs, isCanceled)
            if (result == CloudflareSolveResult.USER_CANCELLED) {
                val lastCancel = prefs.getLong("last_cancel_$host", 0L)
                if (lastCancel > 0L && now - lastCancel < 5L * 60L * 1000L) {
                    prefs.edit().putLong("paused_$host", now + 5L * 60L * 1000L).apply()
                }
                prefs.edit().putLong("last_cancel_$host", now).apply()
            }
            result
        } catch (e: Throwable) {
            CloudflareVerification.cancel(host, waiter)
            CloudflareSolveResult.REQUEST_CANCELLED
        }
    }

    override fun showVerifyNotification(url: String, host: String) {
        runCatching {
            val prefs = app.getSharedPreferences("cloudflare_verify_notify", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val last = prefs.getLong(host, 0L)
            if (now - last < NOTIFY_INTERVAL_MS) return
            prefs.edit().putLong(host, now).apply()

            val pendingIntent = android.app.PendingIntent.getActivity(
                app,
                host.hashCode(),
                CloudflareSolveActivity.newIntent(app, url, host, manualOnly = true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = androidx.core.app.NotificationCompat.Builder(app, eu.kanade.tachiyomi.data.notification.Notifications.CHANNEL_LIBRARY_ERROR)
                .setSmallIcon(eu.kanade.tachiyomi.R.drawable.ic_mangetsu_notification)
                .setContentTitle("Tap to verify $host")
                .setContentText("Open the source and complete the captcha check.")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            val manager = androidx.core.app.NotificationManagerCompat.from(app)
            val canNotify = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    app,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (canNotify && manager.areNotificationsEnabled()) {
                manager.notify(host.hashCode(), notification)
            }
        }
    }

    companion object {
        private const val NOTIFY_INTERVAL_MS = 30L * 60L * 1000L
    }
}
