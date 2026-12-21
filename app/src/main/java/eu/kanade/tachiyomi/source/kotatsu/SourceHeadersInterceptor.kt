package eu.kanade.tachiyomi.source.kotatsu

import android.content.Context
import android.webkit.WebSettings
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import eu.kanade.tachiyomi.source.bundle.ParserBundleHolder
import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.concurrent.ConcurrentHashMap

/**
 * Application interceptor that applies the parser's request headers (and the per-source
 * User-Agent override) to every request tagged with a [MangaSource].
 *
 * Kotatsu parsers tag their OkHttp requests with the source (see OkHttpWebClient.addTags),
 * but Mangetsu never read that tag, so parser requests went out with the wrong headers.
 * This interceptor fixes that without touching the response body.
 */
class SourceHeadersInterceptor(private val context: Context) : Interceptor {

    private val headerCache = ConcurrentHashMap<org.koitharu.kotatsu.parsers.model.MangaSource, okhttp3.Headers>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val source = request.tag(org.koitharu.kotatsu.parsers.model.MangaSource::class.java) ?: return chain.proceed(request)
        val parserSource = source as? ParserMangaSource ?: return chain.proceed(request)

        // Kill switch: advanced preference "kotatsu_compat_layer" (default ON).
        if (!KotatsuCompatPrefs.enabled(context)) {
            return chain.proceed(request)
        }

        return try {
            val builder = request.newBuilder()
            val cachedHeaders = headerCache.getOrPut(source) { buildHeaders(parserSource) }
            for ((name, value) in cachedHeaders) {
                if (request.header(name) == null) {
                    builder.header(name, value)
                }
            }

            // User-Agent resolution order:
            // request header > per-source setting > parser header > device WebView UA.
            if (request.header("User-Agent").isNullOrBlank()) {
                val perSourceUa = readPerSourceUserAgent(parserSource)
                val ua = perSourceUa
                    ?: cachedHeaders["User-Agent"]
                    ?: runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
                if (!ua.isNullOrBlank()) {
                    builder.header("User-Agent", ua)
                }
            }

            chain.proceed(builder.build())
        } catch (e: Throwable) {
            // Never break the request path: fall back to the original request.
            chain.proceed(request)
        }
    }

    private fun buildHeaders(source: ParserMangaSource): okhttp3.Headers {
        return try {
            val loaderContext = KotatsuMangaLoaderContext(context)
            val parser = ParserBundleHolder.bundle.newParser(source, loaderContext)
            parser.getRequestHeaders()
        } catch (e: Throwable) {
            okhttp3.Headers.Builder().build()
        }
    }

    private fun readPerSourceUserAgent(source: ParserMangaSource): String? {
        return try {
            val prefs = context.getSharedPreferences("kotatsu_source_config", Context.MODE_PRIVATE)
            val key = source.title + ":user_agent"
            val value = prefs.getString(key, null)?.trim()
            value?.takeIf { it.isNotBlank() }
        } catch (e: Throwable) {
            null
        }
    }
}

/** Kill switch for the Kotatsu compatibility layer (default ON). */
object KotatsuCompatPrefs {
    private const val PREFS_NAME = "kotatsu_compat"
    private const val KEY_ENABLED = "kotatsu_compat_layer"

    fun enabled(context: Context): Boolean {
        return try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        } catch (e: Throwable) {
            true
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply()
        } catch (e: Throwable) {
            // ignore
        }
    }
}