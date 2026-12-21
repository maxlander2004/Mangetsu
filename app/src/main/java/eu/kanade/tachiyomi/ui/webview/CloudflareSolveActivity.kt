package eu.kanade.tachiyomi.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import eu.kanade.tachiyomi.data.preference.CloudflareSolvePrefs
import eu.kanade.tachiyomi.databinding.ActivityCloudflareSolveBinding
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
import yokai.i18n.MR
import yokai.util.lang.getString

/**
 * Manual step of the Cloudflare solver.
 *
 * The automatic attempt now runs hidden in the network layer and the user never sees it.
 * This dialog opens only when that attempt failed, so the page is shown straight away and
 * the user completes the check by hand.
 */
class CloudflareSolveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCloudflareSolveBinding
    private val handler = Handler(Looper.getMainLooper())

    private var completed = false
    private var checking = false
    private var blockedDetected = false

    private var targetUrl: String = ""
    private var host: String = ""
    private var webViewUserAgent: String = ""
    private var okProbeCount: Int = 0
    private var actionsShown: Boolean = false
    private val challengeCounter = CloudflareChallengeCounter()
    private var limitReached: Boolean = false

    private val manualTimeoutRunnable = Runnable {
        if (!completed) timeoutVerification()
    }

    private val showActionsRunnable = Runnable {
        if (completed) return@Runnable
        actionsShown = true
        binding.manualActions.visibility = View.VISIBLE
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (completed) return
            checkState()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)

        targetUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        host = intent.getStringExtra(EXTRA_HOST).orEmpty()
        if (targetUrl.isBlank() || host.isBlank()) {
            finish()
            return
        }
        // The result was already saved before the dialog was recreated, so there is nothing
        // left to resume. This also covers a process restart after a solved challenge.
        if (savedInstanceState?.getBoolean(STATE_COMPLETED, false) == true) {
            completed = true
            finish()
            return
        }
        co.touchlab.kermit.Logger.i { "Cloudflare manual solve start host=$host" }

        binding = ActivityCloudflareSolveBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Show as a smaller dialog instead of taking over the whole screen.
        window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.78).toInt(),
        )

        binding.manualText.text = getString(MR.strings.captcha_automatic_check_failed)
        binding.manualCloseButton.text = getString(MR.strings.close)
        binding.reloadButton.text = getString(MR.strings.reload)
        binding.desktopButton.text = getString(MR.strings.try_desktop_mode)

        binding.manualCloseButton.setOnClickListener { cancelVerification() }
        binding.reloadButton.setOnClickListener { restartPage(desktop = false) }
        binding.desktopButton.setOnClickListener { restartPage(desktop = true) }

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
        handler.postDelayed(showActionsRunnable, ACTIONS_DELAY_MS)
        handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        binding.webView.loadUrl(targetUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.apply {
            setDefaultSettings()
            settings.javaScriptCanOpenWindowsAutomatically = true
            setOnTouchListener { _, _ ->
                challengeCounter.markTouched()
                false
            }
            webViewClient = object : WebViewClientCompat() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    co.touchlab.kermit.Logger.i { "Cloudflare manual page started host=$host url=$url" }
                    val rayId = runCatching { url.substringAfter("ray=", "").substringBefore("&") }.getOrNull()
                    challengeCounter.onNavigation(rayId, url, System.currentTimeMillis())
                    co.touchlab.kermit.Logger.i { "Cloudflare manual cycle=${challengeCounter.cycles} reason=navigation seconds=${challengeCounter.secondsOnPage()} touched=${challengeCounter.touched}" }
                }
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    co.touchlab.kermit.Logger.i { "Cloudflare manual page finished host=$host url=$url title=${view.title}" }
                    view.evaluateJavascript(
                        "(function(){try{return JSON.stringify({ua:navigator.userAgent,brands:(navigator.userAgentData&&navigator.userAgentData.brands)||null,webdriver:navigator.webdriver});}catch(e){return '{}';}})();",
                    ) { raw -> co.touchlab.kermit.Logger.i { "Cloudflare manual navigator host=$host raw=$raw" } }
                    val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                    val clearance = cookies?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("cf_clearance=") }
                    co.touchlab.kermit.Logger.i { "Cloudflare manual cf_clearance host=$host value=${clearance?.take(24) ?: "none"}" }
                    checkState()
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

    private fun restartPage(desktop: Boolean) {
        if (completed) return
        okProbeCount = 0
        actionsShown = false
        binding.manualActions.visibility = View.GONE
        webViewUserAgent = resolveUserAgent(desktop)
        binding.webView.settings.userAgentString = webViewUserAgent
        applyWebViewMetadata(desktop)
        handler.removeCallbacks(manualTimeoutRunnable)
        handler.removeCallbacks(showActionsRunnable)
        handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
        handler.postDelayed(showActionsRunnable, ACTIONS_DELAY_MS)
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
                    binding.manualActions.visibility = View.VISIBLE
                }
                state == "ok" -> {
                    val clearance = runCatching { android.webkit.CookieManager.getInstance().getCookie(binding.webView.url) }
                        .getOrNull()?.contains("cf_clearance=") == true
                    if (clearance) {
                        // Cookie present and page no longer a challenge: succeed right away.
                        succeed()
                    } else {
                        okProbeCount++
                        if (okProbeCount >= 3) succeed()
                    }
                }
                state == "challenge" || state == "loading" || state == "interactive" -> {
                    okProbeCount = 0
                    val clearance = runCatching { android.webkit.CookieManager.getInstance().getCookie(binding.webView.url) }
                        .getOrNull()?.contains("cf_clearance=") == true
                    if (clearance) {
                        // Cookie present: accept immediately.
                        succeed()
                        return@evaluateJavascript
                    }
                    if (state == "challenge" && !limitReached) {
                        co.touchlab.kermit.Logger.i {
                            "Cloudflare manual challenge cycle=${challengeCounter.cycles} host=$host " +
                                "seconds=${challengeCounter.secondsOnPage()} touched=${challengeCounter.touched}"
                        }
                        if (challengeCounter.cycles >= 5) {
                            limitReached = true
                            showNonBlockingBanner()
                        }
                    }
                }
                else -> {
                    okProbeCount = 0
                }
            }
        }
    }

    private fun showNonBlockingBanner() {
        if (completed) return
        co.touchlab.kermit.Logger.w { "Cloudflare manual repeated challenge host=$host cycles=${challengeCounter.cycles}" }
        // Only pause/flip once the real cycle limit is reached.
        CloudflareSolvePrefs.flipBrowserLikeUserAgent(this, host)
        runCatching { eu.kanade.tachiyomi.network.CloudflareHostBreaker.pause(host) }
        actionsShown = true
        binding.manualActions.visibility = View.VISIBLE
        binding.manualText.text = "Cloudflare keeps rejecting this device or network"
        // Wire "Open in browser" and "Cancel" into the existing action buttons.
        binding.reloadButton.text = "Open in browser"
        binding.reloadButton.setOnClickListener {
            runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl))) }
        }
        binding.manualCloseButton.setOnClickListener { cancelVerification() }
        // Keep the WebView visible and tappable; do NOT complete or stop polling.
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
        CloudflareVerification.complete(host, CloudflareSolveResult.SOLVED_MANUAL)
        setResult(RESULT_OK)
        finish()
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

    private fun clearClearance() {
        runCatching {
            CookieManager.getInstance().setCookie(targetUrl, "cf_clearance=; Max-Age=0; Path=/")
            CookieManager.getInstance().setCookie(targetUrl, "cf_clearance=; Max-Age=0; Path=/; Domain=.$host")
            CookieManager.getInstance().flush()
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
        private const val POLL_INTERVAL_MS = 900L
        private const val STATE_COMPLETED = "state_completed"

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
            // The dialog is always the manual step now.
            val intent = CloudflareSolveActivity.newIntent(app, url, host, manualOnly = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            app.startActivity(intent)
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
