package eu.kanade.tachiyomi.data.cover

import android.graphics.BitmapFactory
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.NetworkHelper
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
    suspend fun fetchFromSource(source: HttpSource?, url: String): Loaded? {
        return try {
            val resolved = when (source) {
                is KotatsuCatalogueSource -> KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, url)
                else -> url
            }
            val request = when (source) {
                is KotatsuCatalogueSource -> source.coverRequest(resolved)
                else -> Request.Builder().url(resolved).apply {
                    source?.headers?.let { headers(it) }
                    header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                }.build()
            }
            val client = source?.client ?: network.client
            execute(client, request, resolved)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.d { "Cover source request failed for $url: ${e.message}" }
            null
        }
    }

    /** Fetches a public database cover without any source cookies or headers. */
    suspend fun fetchExternal(url: String): Loaded? {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return null
        val request = Request.Builder()
            .url(url)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .header("User-Agent", network.defaultUserAgent)
            .build()
        return execute(network.client, request, url)
    }

    private suspend fun execute(
        client: okhttp3.OkHttpClient,
        request: Request,
        url: String,
    ): Loaded? = withTimeoutOrNull(TIMEOUT_MS) {
        try {
            val response = client.newCall(request).await()
            response.use { res ->
                if (!res.isSuccessful) return@use null
                val contentType = res.body?.contentType()?.toString()
                if (contentType != null && !contentType.lowercase().startsWith("image/")) {
                    return@use null
                }
                val bytes = res.body?.bytes() ?: return@use null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val result = CoverImageValidator.validate(bytes, contentType, bounds.outWidth, bounds.outHeight)
                if (!result.valid) {
                    Logger.d { "Rejected cover from $url: ${result.reason}" }
                    return@use null
                }
                Loaded(url, bytes, bounds.outWidth, bounds.outHeight, result)
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.d { "Cover request failed for $url: ${e.message}" }
            null
        }
    }

    fun save(loaded: Loaded, keyUrl: String = loaded.url): File? = coverCache.saveCoverBytes(keyUrl, loaded.bytes)

    companion object {
        private const val TIMEOUT_MS = 15_000L
    }
}
