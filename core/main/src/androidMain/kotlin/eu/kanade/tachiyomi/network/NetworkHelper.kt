package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit
import okhttp3.Cache
import okhttp3.OkHttpClient

class NetworkHelper(
    val context: Context,
    private val preferences: NetworkPreferences,
    private val cloudflareUiSolver: CloudflareUiSolver? = null,
    private val cloudflareEnabledSourceChecker: (String) -> Boolean = { true },
    private val cloudflareAutoSolveDisabledChecker: (String) -> Boolean = { false },
    private val cloudflareNotificationsDisabledChecker: (String) -> Boolean = { false },
    private val cloudflareBrowserLikeUaChecker: (String) -> Boolean = { true },
    private val sourceHeadersInterceptor: okhttp3.Interceptor? = null,
    private val block: (OkHttpClient.Builder) -> Unit,
) {

    val cookieJar = AndroidCookieJar()

    val client: OkHttpClient = run {
        val trustManager = createPermissiveTrustManager()
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        val builder = OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .cookieJar(cookieJar)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .cache(
                Cache(
                    directory = File(context.cacheDir, "network_cache"),
                    maxSize = 5L * 1024 * 1024, // 5 MiB
                )
            )
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 24
                // Keep at most 2 requests in flight per host to reduce rate-limit blocks.
                maxRequestsPerHost = 2
            })
            .addInterceptor(UncaughtExceptionInterceptor())
            .apply { sourceHeadersInterceptor?.let { addInterceptor(it) } }
            .addInterceptor(UserAgentInterceptor(::defaultUserAgent, HostUserAgentStore(context), { context }))
            // KeiSource asserts IgnoreGzip/Brotli are absent on the host client.

        block(builder)

        builder.addInterceptor(
            CloudflareInterceptor(
                context = context,
                cookieManager = cookieJar,
                defaultUserAgentProvider = ::defaultUserAgent,
                hostUserAgentStore = HostUserAgentStore(context),
                uiSolver = cloudflareUiSolver,
                enabledSourceChecker = cloudflareEnabledSourceChecker,
                autoSolveDisabledChecker = cloudflareAutoSolveDisabledChecker,
                notificationsDisabledChecker = cloudflareNotificationsDisabledChecker,
                browserLikeUaChecker = cloudflareBrowserLikeUaChecker,
            ),
        )

        // Determine the underlying resolver the user selected, then wrap it in RetryingDns
        // so a one-off failed lookup is retried and a DoH fallback is attempted.
        val delegateDns: okhttp3.Dns = if (preferences.dohProvider().get() == -1) {
            Ipv4FirstDns()
        } else {
            val delegateBuilder = OkHttpClient.Builder()
            when (preferences.dohProvider().get()) {
                PREF_DOH_CLOUDFLARE -> delegateBuilder.dohCloudflare()
                PREF_DOH_GOOGLE -> delegateBuilder.dohGoogle()
                PREF_DOH_ADGUARD -> delegateBuilder.dohAdGuard()
                PREF_DOH_QUAD9 -> delegateBuilder.dohQuad9()
                PREF_DOH_ALIDNS -> delegateBuilder.dohAliDNS()
                PREF_DOH_DNSPOD -> delegateBuilder.dohDNSPod()
                PREF_DOH_360 -> delegateBuilder.doh360()
                PREF_DOH_QUAD101 -> delegateBuilder.dohQuad101()
                PREF_DOH_MULLVAD -> delegateBuilder.dohMullvad()
                PREF_DOH_CONTROLD -> delegateBuilder.dohControlD()
                PREF_DOH_NJALLA -> delegateBuilder.dohNajalla()
                PREF_DOH_SHECAN -> delegateBuilder.dohShecan()
            }
            delegateBuilder.build().dns
        }
        builder.dns(RetryingDns(delegateDns))

        builder.build()
    }

    private fun createPermissiveTrustManager(): X509TrustManager {
        val defaultTrustManager = runCatching {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        }.getOrNull()
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                defaultTrustManager?.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    defaultTrustManager?.checkServerTrusted(chain, authType)
                } catch (e: Exception) {
                    // Fall back to accepting the certificate so sources with broken or
                    // outdated certificate chains can still be downloaded.
                    co.touchlab.kermit.Logger.w(e) { "NetworkHelper: accepting untrusted certificate chain" }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                defaultTrustManager?.acceptedIssuers ?: emptyArray()
        }
    }

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient = client

    val defaultUserAgent
        get() = preferences.defaultUserAgent().get().replace("\n", " ").trim()
}
