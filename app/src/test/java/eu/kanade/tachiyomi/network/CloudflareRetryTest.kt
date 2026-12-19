package eu.kanade.tachiyomi.network

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareRetryTest {

    @Test
    fun retrySendsFreshClearanceCookieInsteadOfStaleHeader() {
        val server = MockWebServer()
        server.start()
        try {
            val host = server.hostName
            val url = server.url("/page")
            val freshCookie = Cookie.Builder()
                .name("cf_clearance")
                .value("fresh")
                .domain(host)
                .path("/")
                .build()
            // Before the solve the jar has no clearance, like a stale WebView cookie store.
            val solved = AtomicBoolean(false)
            val jar = object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
                override fun loadForRequest(url: HttpUrl): List<Cookie> =
                    if (solved.get()) listOf(freshCookie) else emptyList()
            }
            // Records the Cookie header as the application sees it, before OkHttp's
            // BridgeInterceptor replaces it with the CookieJar cookies.
            val appCookie = AtomicReference<String?>()
            val captureCookies = Interceptor { chain ->
                appCookie.set(chain.request().header("Cookie"))
                chain.proceed(chain.request())
            }
            val client = OkHttpClient.Builder()
                .cookieJar(jar)
                .addInterceptor(captureCookies)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            server.enqueue(
                MockResponse.Builder()
                    .code(403)
                    .setHeader("cf-mitigated", "challenge")
                    .body("<html><title>Just a moment...</title></html>")
                    .build(),
            )
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())

            // A request with a hand-written stale Cookie header, as imageRequest() used to build.
            val first = Request.Builder()
                .url(url)
                .header("Cookie", "cf_clearance=stale")
                .build()
            client.newCall(first).execute().use { response ->
                assertEquals(403, response.code)
            }
            val firstSeen = server.takeRequest()
            assertEquals("cf_clearance=stale", firstSeen.headers["Cookie"])
            assertEquals("cf_clearance=stale", appCookie.get())

            // The solve stored a fresh cf_clearance in the cookie jar.
            solved.set(true)
            appCookie.set(null)

            val retry = CloudflareRetry.buildRetryRequest(first, "WebViewUA")
            assertNull(retry.header("Cookie"))
            assertEquals("WebViewUA", retry.header("User-Agent"))

            client.newCall(retry).execute().use { response ->
                assertTrue(response.isSuccessful)
                assertEquals("ok", response.body?.string())
            }
            // The retry request must not carry the stale manual header; the jar supplies fresh.
            assertNull(appCookie.get())
            val secondSeen = server.takeRequest()
            assertEquals("cf_clearance=fresh", secondSeen.headers["Cookie"])
        } finally {
            server.close()
        }
    }
}
