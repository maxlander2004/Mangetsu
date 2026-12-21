package eu.kanade.tachiyomi.data.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.Formatter
import co.touchlab.kermit.Logger
import coil3.imageLoader
import eu.kanade.tachiyomi.data.database.models.updateCoverLastModified
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.withUIContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import okio.buffer
import okio.sink
import java.util.concurrent.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.injectLazy
import yokai.domain.manga.interactor.GetManga
import yokai.i18n.MR
import yokai.util.lang.getString

/**
 * Class used to create cover cache.
 * It is used to store the covers of the library.
 * Names of files are created with the md5 of the thumbnail URL.
 *
 * @param context the application context.
 * @constructor creates an instance of the cover cache.
 */
class CoverCache(val context: Context) {

    companion object {
        private const val COVERS_DIR = "covers"
        private const val CUSTOM_COVERS_DIR = "covers/custom"
        private const val ONLINE_COVERS_DIR = "online_covers"
    }

    private val getManga: GetManga by injectLazy()
    private val network: NetworkHelper by injectLazy()

    /** Cache directory used for cache management.*/
    val cacheDir = getCacheDir(COVERS_DIR)

    /** Cache directory used for custom cover cache management.*/
    private val customCoverCacheDir = getCacheDir(CUSTOM_COVERS_DIR)

    /** Cache directory used for covers not in library management.*/
    private val onlineCoverDirectory = File(context.cacheDir, ONLINE_COVERS_DIR).also { it.mkdirs() }

    private val maxOnlineCacheSize = 50L * 1024L * 1024L // 50 MB

    private var lastClean = 0L

    @Volatile
    var lastCoverSaveMs: Long = 0L
        private set

    /**
     * The interval after which this cache should be invalidated. 1 hour shouldn't cause major
     * issues, as the cache is only used for UI feedback.
     */
    private val renewInterval = TimeUnit.HOURS.toMillis(1)

    fun getChapterCacheSize(): String {
        return Formatter.formatFileSize(context, DiskUtil.getDirectorySize(cacheDir))
    }

    fun getOnlineCoverCacheSize(): String {
        return Formatter.formatFileSize(context, DiskUtil.getDirectorySize(onlineCoverDirectory))
    }

    suspend fun deleteOldCovers() {
        // Never run within 10 minutes of a cover save: freshly saved files must survive.
        if (System.currentTimeMillis() - lastCoverSaveMs < 10 * 60 * 1000L) {
            co.touchlab.kermit.Logger.i { "CoverCache.deleteOldCovers skipped: recent cover save" }
            return
        }
        var deletedSize = 0L
        val favorites = runCatching { getManga.awaitFavorites() }.getOrNull() ?: return
        if (favorites.isEmpty()) return
        // If any favourite has a blank URL, do not delete: those titles are not "not in list".
        if (favorites.any { it.thumbnail_url.isNullOrBlank() }) {
            co.touchlab.kermit.Logger.i { "CoverCache.deleteOldCovers skipped: blank urls present" }
            return
        }
        val urls = favorites.mapNotNull {
            it.thumbnail_url?.let { url ->
                it.updateCoverLastModified()
                return@mapNotNull DiskUtil.hashKeyForDisk(url)
            }
            null
        }
        if (urls.isEmpty()) return
        val deletedNames = mutableListOf<String>()
        val files = cacheDir.listFiles()?.iterator() ?: return
        while (files.hasNext()) {
            val file = files.next()
            if (file.isFile && file.name !in urls) {
                deletedSize += file.length()
                if (deletedNames.size < 5) deletedNames.add(file.name)
                file.delete()
            }
        }
        co.touchlab.kermit.Logger.i { "CoverCache.deleteOldCovers deleted=${deletedNames.size}+ (first5=$deletedNames)" }
        withUIContext {
            context.toast(
                context.getString(
                    MR.strings.deleted_,
                    Formatter.formatFileSize(context, deletedSize),
                ),
            )
        }
    }

    /**
     * Clear out all online covers
     */
    suspend fun deleteAllCachedCovers() {
        val directory = onlineCoverDirectory
        var deletedSize = 0L
        val files =
            directory.listFiles()?.sortedBy { it.lastModified() }?.iterator() ?: return
        while (files.hasNext()) {
            val file = files.next()
            deletedSize += file.length()
            file.delete()
        }
        withContext(Dispatchers.Main) {
            context.toast(
                context.getString(
                    MR.strings.deleted_,
                    Formatter.formatFileSize(context, deletedSize),
                ),
            )
        }
        context.imageLoader.memoryCache?.clear()

        lastClean = System.currentTimeMillis()
    }

    /**
     * Clear out online covers until its under a certain size
     */
    suspend fun deleteCachedCovers() {
        withIOContext {
            if (lastClean + renewInterval < System.currentTimeMillis()) {
                try {
                    val directory = onlineCoverDirectory
                    val size = DiskUtil.getDirectorySize(directory)
                    if (size <= maxOnlineCacheSize) {
                        return@withIOContext
                    }
                    var deletedSize = 0L
                    val files = directory.listFiles()?.sortedBy { it.lastModified() }?.iterator()
                        ?: return@withIOContext
                    while (files.hasNext()) {
                        val file = files.next()
                        deletedSize += file.length()
                        file.delete()
                        if (size - deletedSize <= maxOnlineCacheSize) {
                            break
                        }
                    }
                } catch (e: Exception) {
                    Logger.e(e) { "Unable to delete unused cover cache" }
                }
                lastClean = System.currentTimeMillis()
            }
        }
    }

    /**
     * Returns the custom cover from cache.
     *
     * @param manga the manga.
     * @return cover image.
     */
    fun getCustomCoverFile(manga: Manga): File = getCustomCoverFile(manga.id)

    fun getCustomCoverFile(mangaId: Long?): File {
        return File(customCoverCacheDir, DiskUtil.hashKeyForDisk(mangaId.toString()))
    }

    /**
     * Saves the given stream as the manga's custom cover to cache.
     *
     * @param manga the manga.
     * @param inputStream the stream to copy.
     * @throws IOException if there's any error.
     */
    @Throws(IOException::class)
    fun setCustomCoverToCache(manga: Manga, inputStream: InputStream) {
        val imageBytes = inputStream.readBytes()
        inputStream.close()
        setCustomCoverToCache(manga, imageBytes)
    }

    /**
     * Saves already downloaded bytes as the permanent custom cover of [manga].
     * The file lives in the custom cover folder, so the tile reads it offline and an
     * automatic search never replaces it.
     */
    @Throws(IOException::class)
    fun setCustomCoverToCache(manga: Manga, imageBytes: ByteArray) {
        val maxTextureSize = 4096f

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)

        val originalWidth = bounds.outWidth
        val originalHeight = bounds.outHeight

        val sampleSize = calculateInSampleSize(originalWidth, originalHeight, maxTextureSize.toInt())

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = if (sampleSize > 1) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }

        var bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOptions)
            ?: throw IOException("Failed to decode image")

        if (maxOf(bitmap.width, bitmap.height) > maxTextureSize) {
            val widthRatio = bitmap.width / maxTextureSize
            val heightRatio = bitmap.height / maxTextureSize

            val targetWidth: Float
            val targetHeight: Float

            if (widthRatio >= heightRatio) {
                targetWidth = maxTextureSize
                targetHeight = (targetWidth / bitmap.width) * bitmap.height
            } else {
                targetHeight = maxTextureSize
                targetWidth = (targetHeight / bitmap.height) * bitmap.width
            }

            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetWidth.toInt(), targetHeight.toInt(), true)
            bitmap.recycle()
            bitmap = scaledBitmap
        }
        val target = getCustomCoverFile(manga)
        val out = java.io.ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        bitmap.compress(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                Bitmap.CompressFormat.WEBP_LOSSLESS
            else
                Bitmap.CompressFormat.WEBP,
            100,
            out,
        )
        bitmap.recycle()
        val bytes = out.toByteArray()
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidStoredCover(bytes, width, height)) {
            throw IOException("Invalid cover image")
        }
        // Atomic write: keep the old cover until the new file is complete.
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.delete()
        try {
            temp.writeBytes(bytes)
            if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidCover(temp)) {
                throw IOException("Invalid cover file")
            }
            try {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: Exception) {
                temp.copyTo(target, overwrite = true)
            }
            lastCoverSaveMs = System.currentTimeMillis()
        } finally {
            temp.delete()
        }
    }

    /**
     * Calculate the largest inSampleSize value that is a power of 2 and keeps both
     * height and width larger than the requested height and width.
     *
     * @param width the original image width.
     * @param height the original image height.
     * @param maxSize the maximum allowed dimension.
     * @return the sample size to use for BitmapFactory.Options.
     */
    private fun calculateInSampleSize(width: Int, height: Int, maxSize: Int): Int {
        var inSampleSize = 1
        if (height > maxSize || width > maxSize) {
            val halfHeight = height / 2
            val halfWidth = width / 2

            while ((halfHeight / inSampleSize) >= maxSize && (halfWidth / inSampleSize) >= maxSize) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * Delete custom cover of the manga from the cache
     *
     * @param manga the manga.
     * @return whether the cover was deleted.
     */
    fun deleteCustomCover(manga: Manga): Boolean {
        val result = getCustomCoverFile(manga).let {
            it.exists() && it.delete()
        }
        return result
    }

    /**
     * Returns the cover from cache.
     *
     * @param mangaThumbnailUrl the thumbnail url.
     * @return cover image.
     */
    fun getCoverFile(mangaThumbnailUrl: String?, isOnline: Boolean = false): File? {
        return mangaThumbnailUrl?.let {
            File(if (!isOnline) cacheDir else onlineCoverDirectory, DiskUtil.hashKeyForDisk(it))
        }
    }

    /**
     * Delete the cover file from the disk cache and optional from memory cache
     *
     * @param thumbnailUrl the thumbnail url.
     * @return status of deletion.
     */
    fun deleteFromCache(
        manga: Manga,
        deleteCustom: Boolean = true,
    ) {
        // Check if url is empty.
        if (manga.thumbnail_url.isNullOrEmpty()) return

        // Remove file
        getCoverFile(manga.thumbnail_url, !manga.favorite)?.let {
            if (it.exists()) it.delete()
        }
        if (deleteCustom) deleteCustomCover(manga)
    }


    /** Saves already validated image bytes under the normal cover cache key for [url].
     *  Resizes large covers to a max width of 600 px and re-encodes as JPEG to keep
     *  stored covers small (kilobytes) and cheap to serve offline. */
    fun saveCoverBytes(url: String, bytes: ByteArray): File? {
        val file = getCoverFile(url, false) ?: return null
        file.parentFile?.mkdirs()
        // Decode + resize to keep covers small.
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        val resized = resizeCoverBytes(bytes, bounds.outWidth, bounds.outHeight)
        val toWrite = resized ?: bytes
        val rb = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeByteArray(toWrite, 0, toWrite.size, rb) }
        if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidStoredCover(toWrite, rb.outWidth, rb.outHeight)) {
            co.touchlab.kermit.Logger.w { "CoverCache.saveCoverBytes rejected invalid bytes url=$url" }
            return null
        }
        val tempFile = File(file.parentFile, file.name + ".tmp")
        tempFile.delete()
        return try {
            tempFile.writeBytes(toWrite)
            if (!eu.kanade.tachiyomi.data.cover.CoverImageValidator.isValidCover(tempFile)) {
                tempFile.delete()
                return null
            }
            try {
                java.nio.file.Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: Exception) {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }
            tempFile.delete()
            lastCoverSaveMs = System.currentTimeMillis()
            co.touchlab.kermit.Logger.i { "CoverCache.saveCoverBytes url=$url file=${file.name} bytes=${file.length()} exists=${file.exists()}" }
            file
        } catch (e: Exception) {
            tempFile.delete()
            co.touchlab.kermit.Logger.e(e) { "CoverCache.saveCoverBytes failed url=$url file=${file.name}" }
            null
        }
    }

    private fun resizeCoverBytes(bytes: ByteArray, width: Int, height: Int): ByteArray? {
        if (width <= 0 || height <= 0) return null
        val maxDim = 600
        // Only re-encode when the image exceeds the target dimensions; otherwise keep
        // the original bytes (no decode/re-encode, no quality loss, no extra work).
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

    /**
     * Downloads the cover for [manga] and stores it in the library cover folder.
     * Returns true on success.
     */
    suspend fun downloadAndStore(manga: Manga, source: HttpSource?): Boolean = withIOContext {
        val url = manga.thumbnail_url ?: return@withIOContext false
        val resolvedUrl = if (url.startsWith("http", ignoreCase = true)) {
            url
        } else if (source is KotatsuCatalogueSource) {
            KotatsuCatalogueSource.resolveCoverUrl(source.baseUrl, url)
        } else {
            url
        }
        val client = source?.client ?: network.client
        val request = if (source is KotatsuCatalogueSource) {
            source.coverRequest(resolvedUrl)
        } else {
            okhttp3.Request.Builder().apply {
                url(resolvedUrl)
                source?.headers?.let { headers(it) }
            }.build()
        }
        val response = runCatching { client.newCall(request).await() }.getOrNull() ?: return@withIOContext false
        try {
            if (!response.isSuccessful) return@withIOContext false
            val contentType = response.body?.contentType()
            if (contentType?.type != "image") return@withIOContext false
            val bytes = response.body!!.bytes()
            val saved = saveCoverBytes(url, bytes)
            return@withIOContext saved != null
        } finally {
            response.close()
        }
    }

    private fun getCacheDir(dir: String): File {
        return context.getExternalFilesDir(dir)
            ?: File(context.filesDir, dir).also { it.mkdirs() }
    }
}
