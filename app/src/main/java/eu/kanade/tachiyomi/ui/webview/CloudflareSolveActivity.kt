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
 * attempt failed. By default it is a Tachiyomi-style overlay: a translucent, dimmed window
 * with only the Turnstile box floating in the middle, so the app behind stays visible.
 *
 * A kill switch (`cloudflare_overlay_style`, default ON) restores the old full-screen look.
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
    private var fullScreenMode = false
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

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (completed) return
            checkState()
            if (overlayStyle) measureWidget()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overlayStyle = CloudflareSolvePrefs.overlayStyle(this)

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
        // A translucent window (transparent windowBackground) stops the WebView from
        // rendering on many devices (blank/black area). Software rendering fixes it.
        binding.webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)

        val cardParams = binding.card.layoutParams as LinearLayout.LayoutParams
        cardParams.width = ViewGroup.LayoutParams.MATCH_PARENT
        cardParams.height = dp(96)
        cardParams.setMargins(dp(16), 0, dp(16), 0)
        binding.card.layoutParams = cardParams
        // centerBox is a direct child of the root FrameLayout, so it needs FrameLayout params.
        binding.centerBox.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER,
        )
        binding.centerBox.gravity = android.view.Gravity.CENTER_HORIZONTAL
    }

    /** Kill switch OFF: the old opaque full-screen page with the top bar. */
    private fun applyLegacyChrome() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val bg = resolveThemeBackground()
        window.setBackgroundDrawable(ColorDrawable(bg))
        binding.root.setBackgroundColor(bg)
        binding.manualBar.visibility = View.VISIBLE
        binding.manualText.text = getString(MR.strings.captcha_automatic_check_failed)
        binding.manualCloseButton.text = getString(MR.strings.close)
        binding.manualCloseButton.setOnClickListener { cancelVerification() }
        binding.hint.visibility = View.GONE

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
                        view.evaluateJavascript(OVERLAY_STYLE_JS, null)
                        handler.postDelayed({ measureWidget() }, 200)
                        handler.postDelayed({ measureWidget() }, 800)
                    }
                    pageFinishedAt = System.currentTimeMillis()
                    checkState()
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
     * Resizes the card from the real widget height. Reports `full=true` for a full challenge
     * page (title "Just a moment...", logo, text); in that case nothing is hidden and the
     * WebView grows to the whole screen instead.
     */
    private fun measureWidget() {
        if (completed || measuring || fullScreenMode) return
        val view = binding.webView
        measuring = true
        view.evaluateJavascript(WIDGET_METRICS_JS) { raw ->
            measuring = false
            if (completed) return@evaluateJavascript
            val json = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return@evaluateJavascript
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return@evaluateJavascript
            val full = obj.optBoolean("full", false)
            val turnstile = obj.optBoolean("turnstile", false)
            if (full) {
                setFullScreen(true)
            } else if (turnstile) {
                widgetSeen = true
                val height = obj.optDouble("height", 0.0)
                if (height > 0.0) resizeCard(height)
            } else if (!widgetSeen && pageFinishedAt > 0L &&
                System.currentTimeMillis() - pageFinishedAt > NO_WIDGET_GRACE_MS
            ) {
                // A page without a Turnstile box must not stay in the small card, where it
                // shows as a black box. Grow the card and show the whole page.
                co.touchlab.kermit.Logger.w {
                    "Cloudflare manual no widget found host=$host url=${view.url}"
                }
                setFullScreen(true)
            }
        }
    }

    private fun resizeCard(heightCssPx: Double) {
        val density = resources.displayMetrics.density
        val minPx = dp(80)
        val maxPx = (resources.displayMetrics.heightPixels * 0.9f).toInt()
        val target = (heightCssPx * density).toInt().coerceIn(minPx, maxPx)
        val params = binding.card.layoutParams
        if (params.height != target) {
            params.height = target
            binding.card.layoutParams = params
        }
    }

    /** Full challenge page: show the whole page, hide nothing. */
    private fun setFullScreen(full: Boolean) {
        if (fullScreenMode == full) return
        fullScreenMode = full
        binding.hint.visibility = View.GONE
        val cardParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (full) ViewGroup.LayoutParams.MATCH_PARENT else dp(96),
        )
        if (!full) cardParams.setMargins(dp(16), 0, dp(16), 0)
        binding.card.layoutParams = cardParams
        binding.centerBox.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (full) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER,
        )
        binding.centerBox.gravity = android.view.Gravity.CENTER_HORIZONTAL
    }

    private fun restartPage(desktop: Boolean) {
        if (completed) return
        okProbeCount = 0
        bannerShown = false
        limitReached = false
        fullScreenMode = false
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

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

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
        private const val ACTIONS_DELAY_MS = 60_000L
        private const val LEGACY_ACTIONS_DELAY_MS = 20_000L
        private const val HINT_DELAY_MS = 10_000L
        private const val POLL_INTERVAL_MS = 900L
        private const val GREEN_HOLD_MS = 600L
        private const val MAX_CYCLES = 5
        private const val STATE_COMPLETED = "state_completed"

        /** How long a page may run without a Turnstile box before the card grows. */
        private const val NO_WIDGET_GRACE_MS = 4_000L

        /**
         * Makes the page background transparent and, for the usual Turnstile widget, hides
         * every other element so only the "Verify you are human" box is drawn.
         * Returns "full" (and hides nothing) for a full challenge page.
         */
        private const val OVERLAY_STYLE_JS = """(function(){
  try {
    var id = 'mangetsu-cf-style';
    var s = document.getElementById(id);
    if (!s) { s = document.createElement('style'); s.id = id; (document.head || document.documentElement).appendChild(s); }
    s.textContent = 'html,body{background:transparent!important;margin:0!important;padding:0!important;}';
    var low = (((document.title || '') + ' ' + (document.body ? document.body.innerText : '')).toLowerCase());
    var full = low.indexOf('just a moment') >= 0 || low.indexOf('checking your browser') >= 0 ||
               low.indexOf('performing security verification') >= 0 || low.indexOf('enable javascript and cookies') >= 0;
    if (full) return 'full';
    var w = document.querySelector('#challenge-stage, .cf-turnstile, #turnstile-wrapper, .cf-browser-verification');
    if (!w) return 'none';
    var node = w;
    while (node && node !== document.body) {
      var p = node.parentElement;
      if (!p) break;
      for (var i = 0; i < p.children.length; i++) {
        var c = p.children[i];
        if (c !== node && c.id !== id) {
          try { c.style.setProperty('display', 'none', 'important'); } catch (e) {}
        }
      }
      node = p;
    }
    return 'widget';
  } catch (e) { return 'err'; }
})()"""

        /** Reports the real widget height and whether this is a full challenge page. */
        private const val WIDGET_METRICS_JS = """(function(){
  try {
    var sel = ['#challenge-stage', '.cf-turnstile', '#turnstile-wrapper', '.cf-browser-verification'];
    var el = null;
    for (var i = 0; i < sel.length; i++) {
      var e = document.querySelector(sel[i]);
      if (e) { var r = e.getBoundingClientRect(); if (r.width > 0 && r.height > 0) { el = e; break; } }
    }
    var low = (((document.title || '') + ' ' + (document.body ? document.body.innerText : '')).toLowerCase());
    var full = low.indexOf('just a moment') >= 0 || low.indexOf('checking your browser') >= 0 ||
               low.indexOf('performing security verification') >= 0 || low.indexOf('enable javascript and cookies') >= 0;
    var h = el ? el.getBoundingClientRect().height : 0;
    return JSON.stringify({turnstile: !!el, full: full, height: Math.round(h)});
  } catch (e) { return JSON.stringify({turnstile: false, full: false, height: 0}); }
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
