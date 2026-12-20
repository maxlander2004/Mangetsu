package eu.kanade.tachiyomi.data.cover

import android.graphics.BitmapFactory
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NoSolve
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/** Downloads and validates cover images. Saves good bytes under the normal cover cache key. */
class CoverImageFetcher(
    private val coverCache: CoverCache,
    private val network: NetworkHelper,
) {
    data class Loaded(val url: String, val bytes: ByteArray, val width: Int, val height: Int, val result: CoverImageValidator.Result)

    data class FetchOutcome(val loaded: Loaded?, val failure: CoverApplyFailure? = null, val detail: String? = null)

    fun isExistingCoverValid(manga: Manga): Boolean {
        val url = manga.thumbnail_url?.takeIf { it.isNotBlank() } ?: return false
        val file = coverCache.getCoverFile(url, false) ?: return false
        if (!file.exists()) return false
        return validateFile(file).valid
    }

    fun validateFile(file: File): CoverImageValidator.Result {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return CoverImageValidator.Result(false, "cannot read file")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return CoverImageValidator.Result(false, "cannot decode image")
        }
        return CoverImageValidator.validate(bytes, null, bounds.outWidth, bounds.outHeight)
    }

    /** Fetches with the title's own source request (Referer, cookies, solver). */
    suspend fun fetchFromSource(source: HttpSource?, url: String): FetchOutcome {
        return try {
            val resolved = when (source) {
                is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, url)
                else -> url
            }
            val request = when (source) {
                is KotatsuCatalogueSource -> source.coverRequest(resolved).newBuilder().tag(NoSolve::class.java, NoSolve).build()
                else -> Request.Builder().url(resolved).apply {
                    source?.headers?.let { headers(it) }
                    header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    tag(NoSolve::class.java, NoSolve)
                }.build()
            }
            val client = source?.client ?: network.client
            execute(client, request, resolved)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.i { "Cover source request failed for $url: ${e.message}" }
            FetchOutcome(null, CoverApplyFailure.NETWORK, e.message)
        }
    }

    /** Fetches a public database cover without any source cookies or headers. */
    suspend fun fetchExternal(url: String): FetchOutcome {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return FetchOutcome(null, CoverApplyFailure.NOT_IMAGE, "not an http url")
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .header("User-Agent", network.defaultUserAgent)
            .tag(NoSolve::class.java, NoSolve)
            .build()
        return execute(network.client, request, url)
    }

    private suspend fun execute(
        client: okhttp3.OkHttpClient,
        request: Request,
        url: String,
    ): FetchOutcome {
        val fastClient = client.newBuilder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
        return withTimeoutOrNull(TIMEOUT_MS) { executeImpl(fastClient, request, url) }
            ?: FetchOutcome(null, CoverApplyFailure.TIMEOUT, "timeout")
    }

    private suspend fun executeImpl(
        client: okhttp3.OkHttpClient,
        request: Request,
        url: String,
    ): FetchOutcome {
        return try {
            val response = client.newCall(request).await()
            response.use { res ->
                if (!res.isSuccessful) {
                    Logger.i { "Cover request $url: HTTP ${res.code}" }
                    return FetchOutcome(null, CoverApplyFailure.HTTP, "HTTP ${res.code}")
                }
                val contentType = res.body?.contentType()?.toString()
                val lc = contentType?.lowercase()
                if (lc != null && (lc.startsWith("text/") || lc.contains("json") || lc.contains("html"))) {
                    Logger.i { "Cover request $url: not an image ($contentType)" }
                    return FetchOutcome(null, CoverApplyFailure.NOT_IMAGE, contentType)
                }
                val contentLength = res.body?.contentLength() ?: -1L
                if (contentLength > 1_500_000L) {
                    Logger.i { "Cover request $url: too large ($contentLength)" }
                    return FetchOutcome(null, CoverApplyFailure.NOT_IMAGE, "too large")
                }
                val bytes = res.body?.bytes() ?: return FetchOutcome(null, CoverApplyFailure.NETWORK, "empty body")
                if (bytes.size > 1_500_000) {
                    Logger.i { "Cover request $url: too large (${bytes.size})" }
                    return FetchOutcome(null, CoverApplyFailure.NOT_IMAGE, "too large")
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var w = bounds.outWidth
                var h = bounds.outHeight
                // Decode fallback for formats BitmapFactory cannot read (e.g. AVIF on older Android).
                if (w <= 0 || h <= 0) {
                    val decoded = decodeWithPlatform(bytes)
                    if (decoded != null) { w = decoded.first; h = decoded.second }
                }
                val result = CoverImageValidator.validate(bytes, contentType, w, h)
                if (!result.valid) {
                    // If BitmapFactory failed but the bytes have a valid image signature, accept
                    // the bytes anyway (the preview pipeline could show them).
                    if (w <= 0 && CoverImageValidator.hasImageSignature(bytes) && !CoverImageValidator.looksLikeHtml(bytes)) {
                        Logger.i { "Cover request $url: accepted by signature (decode unavailable)" }
                        return FetchOutcome(Loaded(url, bytes, 0, 0, CoverImageValidator.Result(true)), null, null)
                    }
                    val reason = result.reason ?: "invalid"
                    val failure = when {
                        reason.contains("too small") -> CoverApplyFailure.TOO_SMALL
                        reason.contains("not an image") || reason.contains("unknown image") -> CoverApplyFailure.NOT_IMAGE
                        else -> CoverApplyFailure.INVALID
                    }
                    Logger.i { "Rejected cover from $url: $reason" }
                    return FetchOutcome(null, failure, reason)
                }
                val (finalBytes, finalW, finalH) = processImage(bytes, w, h)
                FetchOutcome(Loaded(url, finalBytes, finalW, finalH, result), null, null)
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.i { "Cover request failed for $url: ${e.message}" }
            FetchOutcome(null, CoverApplyFailure.NETWORK, e.message)
        }
    }

    /** Scales down to max 720px wide and re-encodes to WebP (~q80) unless the original is already small. */
    private fun processImage(bytes: ByteArray, w: Int, h: Int): Triple<ByteArray, Int, Int> {
        // Keep the original when it is already small.
        if (bytes.size <= 400 * 1024) return Triple(bytes, w, h)
        if (w <= 0 || h <= 0) return Triple(bytes, w, h)
        return try {
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return Triple(bytes, w, h)
            val scaled = if (bitmap.width > 720) {
                val ratio = 720.0 / bitmap.width
                android.graphics.Bitmap.createScaledBitmap(bitmap, 720, (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
            } else bitmap
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.WEBP_LOSSY, 80, out)
            val newBytes = out.toByteArray()
            if (newBytes.size < bytes.size) Triple(newBytes, scaled.width, scaled.height) else Triple(bytes, w, h)
        } catch (e: Throwable) {
            Triple(bytes, w, h)
        }
    }

    fun save(loaded: Loaded, keyUrl: String = loaded.url): File? = coverCache.saveCoverBytes(keyUrl, loaded.bytes)

    private fun decodeWithPlatform(bytes: ByteArray): Pair<Int, Int>? {
        if (android.os.Build.VERSION.SDK_INT < 28) return null
        return runCatching {
            val source = android.graphics.ImageDecoder.createSource(bytes)
            var w = 0
            var h = 0
            android.graphics.ImageDecoder.decodeBitmap(source) { _, info, _ ->
                w = info.size.width
                h = info.size.height
            }
            if (w > 0 && h > 0) w to h else null
        }.getOrNull()
    }

    companion object {
        private const val TIMEOUT_MS = 15_000L
    }
}
