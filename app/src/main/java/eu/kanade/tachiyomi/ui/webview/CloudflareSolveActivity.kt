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
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import eu.kanade.tachiyomi.databinding.ActivityCloudflareSolveBinding
import eu.kanade.tachiyomi.network.AppVisibility
import eu.kanade.tachiyomi.network.CLOUDFLARE_PAGE_STATE_JS
import eu.kanade.tachiyomi.network.CloudflareSolveResult
import eu.kanade.tachiyomi.network.CloudflareUiSolver
import eu.kanade.tachiyomi.network.CloudflareVerification
import eu.kanade.tachiyomi.util.system.WebViewClientCompat
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import yokai.i18n.MR
import yokai.util.lang.getString

/**
 * Shows a real WebView for Cloudflare/CAPTCHA challenges.
 *
 * It first tries to solve automatically with a progress overlay. If that does not finish in time,
 * the overlay hides and the page stays open so the user can tap the CAPTCHA. Once clearance is
 * found, the result is saved and the network request continues.
 */
class CloudflareSolveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCloudflareSolveBinding
    private val handler = Handler(Looper.getMainLooper())

    private var completed = false
    private var autoMode = true
    private var checking = false
    private var blockedDetected = false

    private var targetUrl: String = ""
    private var host: String = ""
    private var oldClearance: String? = null
    private var webViewUserAgent: String = ""
    private var manualOnly: Boolean = false

    private val autoTimeoutRunnable = Runnable {
        if (!completed && autoMode) enterManualMode(blocked = blockedDetected)
    }

    private val manualTimeoutRunnable = Runnable {
        if (!completed) timeoutVerification()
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
        manualOnly = intent.getBooleanExtra(EXTRA_MANUAL_ONLY, false)
        if (targetUrl.isBlank() || host.isBlank()) {
            finish()
            return
        }
        co.touchlab.kermit.Logger.i { "Cloudflare solve start host=$host manualOnly=$manualOnly" }

        binding = ActivityCloudflareSolveBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Show as a smaller dialog instead of taking over the whole screen.
        window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.78).toInt(),
        )

        webViewUserAgent = runCatching { WebSettings.getDefaultUserAgent(this) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"

        oldClearance = getClearance(targetUrl)

        binding.autoText.text = getString(MR.strings.solving_captcha_automatically)
        binding.autoCancelButton.text = getString(MR.strings.cancel)
        binding.manualText.text = getString(MR.strings.captcha_automatic_check_failed)
        binding.manualCloseButton.text = getString(MR.strings.close)

        binding.autoCancelButton.setOnClickListener { cancelVerification() }
        binding.manualCloseButton.setOnClickListener { cancelVerification() }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    cancelVerification()
                }
            },
        )

        setupWebView()

        if (manualOnly) {
            autoMode = false
            binding.autoOverlay.visibility = View.GONE
            binding.manualBar.visibility = View.VISIBLE
            handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
        } else {
            handler.postDelayed(autoTimeoutRunnable, AUTO_TIMEOUT_MS)
        }
        handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        binding.webView.loadUrl(targetUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.apply {
            setDefaultSettings()
            // Use the browser's own User-Agent. Cloudflare ties cf_clearance to it, and a
            // mismatched spoofed User-Agent is a common cause of verification loops.
            settings.userAgentString = webViewUserAgent
            settings.javaScriptCanOpenWindowsAutomatically = true
            webViewClient = object : WebViewClientCompat() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    checkState()
                }
            }
        }
    }

    private fun checkState() {
        if (completed || checking) return
        checking = true
        val clearanceNow = getClearance(targetUrl)
        val cookieChanged = !clearanceNow.isNullOrBlank() && clearanceNow != oldClearance
        binding.webView.evaluateJavascript(CLOUDFLARE_PAGE_STATE_JS) { raw ->
            checking = false
            if (completed) return@evaluateJavascript
            val state = raw?.trim()?.trim('"') ?: ""
            when {
                state == "blocked" -> {
                    blockedDetected = true
                    if (autoMode) enterManualMode(blocked = true)
                }
                state == "ok" -> succeed()
                cookieChanged && state != "challenge" && state != "loading" && state != "empty" -> succeed()
            }
        }
    }

    private fun enterManualMode(blocked: Boolean) {
        co.touchlab.kermit.Logger.w { "Cloudflare solve manual fallback host=$host blocked=$blocked" }
        autoMode = false
        blockedDetected = blocked || blockedDetected
        handler.removeCallbacks(autoTimeoutRunnable)
        handler.removeCallbacks(manualTimeoutRunnable)
        binding.autoOverlay.visibility = View.GONE
        binding.manualBar.visibility = View.VISIBLE
        binding.manualText.text = getString(
            if (blockedDetected) MR.strings.cloudflare_blocked_message else MR.strings.captcha_automatic_check_failed,
        )
        handler.postDelayed(manualTimeoutRunnable, MANUAL_TIMEOUT_MS)
    }

    private fun succeed() {
        if (completed) return
        completed = true
        co.touchlab.kermit.Logger.i { "Cloudflare solve success host=$host" }
        handler.removeCallbacksAndMessages(null)
        CloudflareVerification.recordSolved(host, webViewUserAgent)
        eu.kanade.tachiyomi.network.CloudflareHostBreaker.recordSuccess(host)
        runCatching { CookieManager.getInstance().flush() }
        CloudflareVerification.complete(
            host,
            if (autoMode) CloudflareSolveResult.SOLVED_AUTO else CloudflareSolveResult.SOLVED_MANUAL,
        )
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

    private fun getClearance(url: String): String? {
        val cookies = CookieManager.getInstance().getCookie(url).orEmpty()
        return cookies.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("cf_clearance=") }
            ?.substringAfter("=")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!completed) {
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
        private const val AUTO_TIMEOUT_MS = 15_000L
        private const val MANUAL_TIMEOUT_MS = 90_000L
        private const val POLL_INTERVAL_MS = 900L

        fun newIntent(context: Context, url: String, host: String, manualOnly: Boolean = false): Intent =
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
            val intent = CloudflareSolveActivity.newIntent(app, url, host, manualOnly = manualOnly)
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
            androidx.core.app.NotificationManagerCompat.from(app).notify(host.hashCode(), notification)
        }
    }

    companion object {
        private const val NOTIFY_INTERVAL_MS = 30L * 60L * 1000L
    }
}
