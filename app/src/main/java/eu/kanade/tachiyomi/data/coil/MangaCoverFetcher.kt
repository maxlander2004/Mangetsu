package eu.kanade.tachiyomi.data.coil

import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import co.touchlab.kermit.Logger
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.util.manga.MangaCoverMetadata
import java.io.File
import java.net.HttpURLConnection
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toOkioPath
import okio.Source
import okio.buffer
import okio.sink
import okio.source
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.manga.models.MangaCover

class MangaCoverFetcher(
    private val mangaId: Long?,
    private val url: String?,
    private val isInLibrary: Boolean,
    private val sourceLazy: Lazy<HttpSource?>,
    private val options: Options,
    private val callFactoryLazy: Lazy<Call.Factory>,
    private val diskCacheKeyLazy: Lazy<String>,
    private val coverFileLazy: Lazy<File?>,
    private val customCoverFileLazy: Lazy<File>,
    private val imageLoader: ImageLoader,
) : Fetcher {

    private val diskCacheKey: String
        get() = diskCacheKeyLazy.value

    private val fileScope = CoroutineScope(Job() + Dispatchers.IO)

    override suspend fun fetch(): FetchResult {
        if (options.useCustomCover) {
            val customCoverFile = customCoverFileLazy.value
            if (customCoverFile.exists()) {
                setRatioAndColorsInScope(mangaId, url, isInLibrary, UniFile.fromFile(customCoverFile))
                return fileLoader(customCoverFile)
            }
        }

        if (url == null) error("No cover specified")
        return when (getResourceType(url)) {
            Type.URL -> httpLoader()
            Type.File -> {
                val file = File(url.substringAfter("file://"))
                setRatioAndColorsInScope(mangaId, url, isInLibrary, UniFile.fromFile(file))
                fileLoader(file)
            }
            Type.URI -> {
                setRatioAndColorsInScope(mangaId, url, isInLibrary, UniFile.fromUri(options.context, url.toUri()))
                fileUriLoader(url)
            }
            null -> error("Invalid image")
        }
    }

    private fun fileLoader(file: File): FetchResult {
        return SourceFetchResult(
            source = ImageSource(
                file = file.toOkioPath(),
                fileSystem = FileSystem.SYSTEM,
                diskCacheKey = diskCacheKey,
            ),
            mimeType = "image/*",
            dataSource = DataSource.DISK,
        )
    }

    private fun fileUriLoader(uri: String): FetchResult {
        val source = UniFile.fromUri(options.context, uri.toUri())!!
            .openInputStream()
            .source()
            .buffer()
        return SourceFetchResult(
            source = ImageSource(source = source, fileSystem = FileSystem.SYSTEM),
            mimeType = "image/*",
            dataSource = DataSource.DISK,
        )
    }

    private suspend fun httpLoader(): FetchResult {
        val coverFile = coverFileLazy.value
        if (coverFile?.exists() == true && options.diskCachePolicy.readEnabled) {
            // Validate the stored file before serving it. Older downloads may have saved an
            // HTML/Cloudflare page, a 1x1 placeholder or a tiny image; such a file exists() but
            // cannot be decoded, so Coil would show a blank/error tile and nothing would heal it.
            val bytes = runCatching { coverFile.readBytes() }.getOrNull()
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (bytes != null) runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
            val valid = bytes != null && bytes.size >= 1024 &&
                bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth >= 150 && bounds.outHeight >= 200 &&
                (bounds.outWidth.toDouble() / bounds.outHeight.toDouble()) in 0.4..1.0 &&
                eu.kanade.tachiyomi.data.cover.CoverImageValidator.hasImageSignature(bytes) &&
                !eu.kanade.tachiyomi.data.cover.CoverImageValidator.looksLikeHtml(bytes)
            if (!valid) {
                Logger.w { "MangaCoverFetcher: invalid stored cover ${coverFile.name}, deleting and re-fetching" }
                coverFile.delete()
                // Clear the stored origin so a borrowed/DB cover is not trusted again.
                if (mangaId != null) {
                    runCatching {
                        val updateManga = Injekt.get<yokai.domain.manga.interactor.UpdateManga>()
                        updateManga.await(yokai.domain.manga.models.MangaUpdate(id = mangaId!!, coverOrigin = null))
                    }
                }
            } else {
                if (!isInLibrary) {
                    coverFile.setLastModified(Date().time)
                }
                setRatioAndColorsInScope(mangaId, url, isInLibrary, UniFile.fromFile(coverFile))
                if (eu.kanade.tachiyomi.network.CoverLoadLog.enabled(options.context)) {
                    val src = sourceLazy.value
                    val host = runCatching { url!!.toHttpUrl().host }.getOrNull() ?: ""
                    eu.kanade.tachiyomi.network.CoverLoadLog.record(
                        source = src?.name ?: "unknown",
                        host = host,
                        queueWaitMs = 0, dnsConnectMs = 0, ttfbMs = 0, downloadMs = 0, decodeMs = 0,
                        status = 200, fromCache = true,
                    )
                }
                return fileLoader(coverFile)
            }
        }

        var snapshot = readFromDiskCache()
        try {
            // Fetch from disk cache
            if (snapshot != null) {
                val snapshotCoverCache = moveSnapshotToCoverCache(snapshot, coverFile)
                if (snapshotCoverCache != null) {
                    // Read from cover cache after added to library
                    setRatioAndColorsInScope(mangaId, url, isInLibrary, UniFile.fromFile(snapshotCoverCache))
                    return fileLoader(snapshotCoverCache)
                }

                // Read from snapshot
                setRatioAndColorsInScope(mangaId, url, isInLibrary)
                return SourceFetchResult(
                    source = snapshot.toImageSource(),
                    mimeType = "image/*",
                    dataSource = DataSource.DISK,
                )
            }

            // Fetch from network
            val coverStartMs = System.currentTimeMillis()
            val response = executeNetworkRequest()
            val ttfbMs = System.currentTimeMillis() - coverStartMs
            // Debug-only cover load timing.
            if (eu.kanade.tachiyomi.network.CoverLoadLog.enabled(options.context)) {
                val src = sourceLazy.value
                val host = runCatching { url!!.toHttpUrl().host }.getOrNull() ?: ""
                eu.kanade.tachiyomi.network.CoverLoadLog.record(
                    source = src?.name ?: "unknown",
                    host = host,
                    queueWaitMs = 0,
                    dnsConnectMs = 0,
                    ttfbMs = ttfbMs,
                    downloadMs = 0,
                    decodeMs = 0,
                    status = response.code,
                    fromCache = response.cacheResponse != null,
                )
            }
            val responseBody = checkNotNull(response.body) { "Null response source" }
            try {
                // Read from cover cache after library manga cover updated
                val responseCoverCache = writeResponseToCoverCache(response, coverFile)
                setRatioAndColorsInScope(mangaId, url, isInLibrary)
                if (responseCoverCache != null) {
                    return fileLoader(responseCoverCache)
                }

                // Read from disk cache
                snapshot = writeToDiskCache(response)
                if (snapshot != null) {
                    return SourceFetchResult(
                        source = snapshot.toImageSource(),
                        mimeType = "image/*",
                        dataSource = DataSource.NETWORK,
                    )
                }

                // Read from response if cache is unused or unusable
                return SourceFetchResult(
                    source = ImageSource(source = responseBody.source(), fileSystem = FileSystem.SYSTEM),
                    mimeType = "image/*",
                    dataSource = if (response.cacheResponse != null) DataSource.DISK else DataSource.NETWORK,
                )
            } catch (e: Exception) {
                responseBody.close()
                throw e
            }
        } catch (e: Exception) {
            snapshot?.close()
            throw e
        }
    }

    private suspend fun executeNetworkRequest(): Response {
        val source = sourceLazy.value
        val client = source?.client ?: callFactoryLazy.value
        val request = newRequest()
        val first = runCatching { execute(client, request) }
        if (first.isSuccess) return first.getOrThrow()

        // Retry transient network failures once with a short backoff so a single slow
        // or dropped connection does not leave the row loading forever.
        val firstError = first.exceptionOrNull()
        val retryable = firstError?.message?.let { msg ->
            msg.contains("timeout", ignoreCase = true) ||
                msg.contains("connection closed", ignoreCase = true) ||
                msg.contains("reset", ignoreCase = true) ||
                msg.contains("522") ||
                msg.contains("resolve host", ignoreCase = true)
        } ?: false
        if (retryable && firstError !is kotlinx.coroutines.CancellationException) {
            kotlinx.coroutines.delay(500)
            val retry = runCatching { execute(client, request) }
            if (retry.isSuccess) return retry.getOrThrow()
        }

        // Kotatsu cover requests carry the parser's Referer/Origin. Some CDNs reject
        // another site's Origin, so retry once with a plain image request.
        if (source is KotatsuCatalogueSource) {
            val resolvedUrl = if (url!!.startsWith("http", ignoreCase = true)) {
                url!!
            } else {
                KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, url!!)
            }
            val plainBuilder = Request.Builder()
                .url(resolvedUrl)
                .header("Referer", source.baseUrl.trimEnd('/') + "/")
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            // Carry the parser's headers and any clearance cookies on the plain retry too.
            source.headers.names().forEach { name ->
                source.headers[name]?.let { plainBuilder.header(name, it) }
            }
            runCatching {
                val cookieJar = (source.client as? okhttp3.OkHttpClient)?.cookieJar
                val cookies = cookieJar?.loadForRequest(resolvedUrl.toHttpUrl()).orEmpty()
                if (cookies.isNotEmpty()) {
                    plainBuilder.header("Cookie", cookies.joinToString("; ") { "${it.name}=${it.value}" })
                }
            }
            val plain = plainBuilder.build()
            val second = runCatching { execute(callFactoryLazy.value, plain) }
            if (second.isSuccess) return second.getOrThrow()
            val err = second.exceptionOrNull() ?: first.exceptionOrNull()!!
            if (err is kotlinx.coroutines.CancellationException) throw err
            Logger.e(err) {
                "Cover request failed for ${request.url} and plain retry"
            }
        }
        throw first.exceptionOrNull() ?: IOException("Cover request failed")
    }

    private suspend fun execute(client: Call.Factory, request: Request): Response {
        val response = client.newCall(request).await()
        if (!response.isSuccessful && response.code != HttpURLConnection.HTTP_NOT_MODIFIED) {
            response.close()
            throw IOException("HTTP ${response.code} ${response.message} for ${request.url}")
        }
        val contentType = response.body?.contentType()
        if (contentType?.type != "image") {
            val snippet = runCatching { response.peekBody(200).string() }.getOrDefault("")
            response.close()
            throw IOException("Non-image cover response: $contentType ${snippet.take(100)}")
        }
        return response
    }

    private fun newRequest(): Request {
        val source = sourceLazy.value
        // Resolve relative cover URLs against the source base URL.
        val resolvedUrl = if (url!!.startsWith("http", ignoreCase = true)) {
            url!!
        } else if (source is KotatsuCatalogueSource) {
            KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, url!!)
        } else {
            url!!
        }

        // Kotatsu sources need the same Referer logic as page images.
        if (source is KotatsuCatalogueSource) {
            return source.coverRequest(resolvedUrl)
        }

        val request = Request.Builder().apply {
            url(resolvedUrl)

            val sourceHeaders = source?.headers
            if (sourceHeaders != null)
                headers(sourceHeaders)
        }

        val diskRead = options.diskCachePolicy.readEnabled
        val networkRead = options.networkCachePolicy.readEnabled
        val onlyCache = !networkRead && diskRead
        val forceNetwork = networkRead && !diskRead
        val none = !networkRead && !diskRead
        when {
            onlyCache -> {
                request.cacheControl(CacheControl.FORCE_CACHE)
            }
            forceNetwork -> if (options.diskCachePolicy.writeEnabled) {
                request.cacheControl(CacheControl.FORCE_NETWORK)
            } else {
                request.cacheControl(CACHE_CONTROL_FORCE_NETWORK_NO_CACHE)
            }
            none -> {
                // This causes the request to fail with a 504 Unsatisfiable Request.
                request.cacheControl(CACHE_CONTROL_NO_NETWORK_NO_CACHE)
            }
        }

        return request.build()
    }

    private fun moveSnapshotToCoverCache(snapshot: DiskCache.Snapshot, cacheFile: File?): File? {
        if (cacheFile == null) return null
        return try {
            imageLoader.diskCache?.run {
                fileSystem.source(snapshot.data).use { input ->
                    writeSourceToCoverCache(input, cacheFile)
                }
                remove(diskCacheKey)
            }
            cacheFile.takeIf { it.exists() }
        } catch (e: Exception) {
            Logger.e(e) { "Failed to write snapshot data to cover cache ${cacheFile.name}" }
            null
        }
    }

    private fun writeResponseToCoverCache(response: Response, cacheFile: File?): File? {
        if (cacheFile == null || !options.diskCachePolicy.writeEnabled) return null
        return try {
            val bytes = response.peekBody(Long.MAX_VALUE).bytes()
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
            if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidStoredCover(bytes, bounds.outWidth, bounds.outHeight)) {
                Logger.w { "Rejected cover response for ${cacheFile.name}: invalid image" }
                return null
            }
            // Resize large covers to a max width of 600 px and re-encode as JPEG so that
            // covers fetched while browsing stay small (kilobytes) instead of full-res.
            val toWrite = resizeCoverBytes(bytes, bounds.outWidth, bounds.outHeight) ?: bytes
            val rb = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { android.graphics.BitmapFactory.decodeByteArray(toWrite, 0, toWrite.size, rb) }
            if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidStoredCover(toWrite, rb.outWidth, rb.outHeight)) {
                Logger.w { "Rejected resized cover response for ${cacheFile.name}: invalid image" }
                return null
            }
            cacheFile.parentFile?.mkdirs()
            val tempFile = File(cacheFile.parentFile, cacheFile.name + ".tmp")
            tempFile.delete()
            tempFile.writeBytes(toWrite)
            try {
                java.nio.file.Files.move(
                    tempFile.toPath(),
                    cacheFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: Exception) {
                tempFile.copyTo(cacheFile, overwrite = true)
                tempFile.delete()
            }
            tempFile.delete()
            cacheFile.takeIf { it.exists() }
        } catch (e: Exception) {
            Logger.e(e) { "Failed to write response data to cover cache ${cacheFile.name}" }
            null
        }
    }

    private fun resizeCoverBytes(bytes: ByteArray, width: Int, height: Int): ByteArray? {
        if (width <= 0 || height <= 0) return null
        val maxDim = 600
        // Only re-encode when the image exceeds the target dimensions.
        if (width <= maxDim && height <= maxDim) return null
        return try {
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val scale = if (maxOf(bitmap.width, bitmap.height) > maxDim) {
                maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
            } else 1f
            val scaled = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else bitmap
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    private fun writeSourceToCoverCache(input: Source, cacheFile: File) {
        cacheFile.parentFile?.mkdirs()
        val tempFile = File(cacheFile.parentFile, cacheFile.name + ".tmp")
        tempFile.delete()
        try {
            tempFile.sink().buffer().use { output ->
                output.writeAll(input)
            }
            val bytes = tempFile.readBytes()
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
            if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidStoredCover(bytes, bounds.outWidth, bounds.outHeight)) {
                tempFile.delete()
                throw java.io.IOException("invalid cover image")
            }
            try {
                java.nio.file.Files.move(
                    tempFile.toPath(),
                    cacheFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: Exception) {
                tempFile.copyTo(cacheFile, overwrite = true)
                tempFile.delete()
            }
            tempFile.delete()
        } catch (e: Exception) {
            tempFile.delete()
            cacheFile.delete()
            throw e
        }
    }

    private fun readFromDiskCache(): DiskCache.Snapshot? {
        return if (options.diskCachePolicy.readEnabled) {
            imageLoader.diskCache?.openSnapshot(diskCacheKey)
        } else {
            null
        }
    }

    private fun writeToDiskCache(
        response: Response,
    ): DiskCache.Snapshot? {
        val diskCache = imageLoader.diskCache
        val editor = diskCache?.openEditor(diskCacheKey) ?: return null
        try {
            diskCache.fileSystem.write(editor.data) {
                response.body.source().readAll(this)
            }
            return editor.commitAndOpenSnapshot()
        } catch (e: Exception) {
            try {
                editor.abort()
            } catch (ignored: Exception) {
            }
            throw e
        }
    }

    private fun DiskCache.Snapshot.toImageSource(): ImageSource {
        return ImageSource(
            file = data,
            fileSystem = FileSystem.SYSTEM,
            diskCacheKey = diskCacheKey,
            closeable = this,
        )
    }

    private fun setRatioAndColorsInScope(mangaId: Long?, mangaThumbnailUrl: String?, isInLibrary: Boolean, ogFile: UniFile? = null, force: Boolean = false) {
        fileScope.launch {
            MangaCoverMetadata.setRatioAndColors(mangaId, mangaThumbnailUrl, isInLibrary, ogFile, force)
        }
    }

    /** Modified from [MimeTypeMap.getFileExtensionFromUrl] to be more permissive with special characters. */
    private fun MimeTypeMap.getMimeTypeFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) {
            return null
        }

        val extension = url
            .substringBeforeLast('#') // Strip the fragment.
            .substringBeforeLast('?') // Strip the query.
            .substringAfterLast('/') // Get the last path segment.
            .substringAfterLast('.', missingDelimiterValue = "") // Get the file extension.

        return getMimeTypeFromExtension(extension)
    }

    private fun getResourceType(cover: String?): Type? {
        return when {
            cover.isNullOrEmpty() -> null
            cover.startsWith("http", true) || cover.startsWith("Custom-", true) -> Type.URL
            cover.startsWith("/") || cover.startsWith("file://") -> Type.File
            cover.startsWith("content") -> Type.URI
            else -> null
        }
    }

    class MangaFactory(
        private val callFactoryLazy: Lazy<Call.Factory>,
    ) : Fetcher.Factory<Manga> {

        private val coverCache: CoverCache by injectLazy()
        private val sourceManager: SourceManager by injectLazy()

        override fun create(data: Manga, options: Options, imageLoader: ImageLoader): Fetcher {
            return MangaCoverFetcher(
                mangaId = data.id,
                url = data.thumbnail_url,
                isInLibrary = data.favorite,
                sourceLazy = lazy { sourceManager.get(data.source) as? HttpSource },
                options = options,
                callFactoryLazy = callFactoryLazy,
                diskCacheKeyLazy = lazy { imageLoader.components.key(data, options)!! },
                coverFileLazy = lazy { coverCache.getCoverFile(data.thumbnail_url, !data.favorite) },
                customCoverFileLazy = lazy { coverCache.getCustomCoverFile(data) },
                imageLoader = imageLoader,
            )
        }
    }

    class MangaCoverFactory(
        private val callFactoryLazy: Lazy<Call.Factory>,
    ) : Fetcher.Factory<MangaCover> {

        private val coverCache: CoverCache by injectLazy()
        private val sourceManager: SourceManager by injectLazy()

        override fun create(data: MangaCover, options: Options, imageLoader: ImageLoader): Fetcher {
            return MangaCoverFetcher(
                mangaId = data.mangaId,
                url = data.url,
                isInLibrary = data.inLibrary,
                sourceLazy = lazy { sourceManager.get(data.sourceId) as? HttpSource },
                options = options,
                callFactoryLazy = callFactoryLazy,
                diskCacheKeyLazy = lazy { imageLoader.components.key(data, options)!! },
                coverFileLazy = lazy { coverCache.getCoverFile(data.url, !data.inLibrary) },
                customCoverFileLazy = lazy { coverCache.getCustomCoverFile(data.mangaId) },
                imageLoader = imageLoader,
            )
        }
    }

    private enum class Type {
        File, URL, URI;
    }

    companion object {
        private val CACHE_CONTROL_FORCE_NETWORK_NO_CACHE = CacheControl.Builder().noCache().noStore().build()
        private val CACHE_CONTROL_NO_NETWORK_NO_CACHE = CacheControl.Builder().noCache().onlyIfCached().build()
    }
}
