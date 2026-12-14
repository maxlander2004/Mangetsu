package eu.kanade.tachiyomi.source

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import android.widget.ImageView
import coil3.load
import coil3.request.crossfade
import eu.kanade.tachiyomi.source.online.HttpSource
import java.io.File
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Returns the URLs that most likely hold the site logo of [this] source, best first. */
fun Source.faviconUrls(): List<String> = faviconUrlsFor((this as? HttpSource)?.baseUrl)

/** Same as [Source.faviconUrls], for a stored base URL such as [KotatsuSourceItem.baseUrl]. */
fun faviconUrlsFor(baseUrl: String?): List<String> {
    val base = baseUrl?.trim()?.trimEnd('/').orEmpty()
    if (base.isBlank()) return emptyList()
    val host = runCatching {
        java.net.URI(if (base.contains("://")) base else "https://$base").host
    }.getOrNull()?.substringAfter("www.")?.lowercase()
    return buildList {
        if (host != null) {
            add("$base/favicon.ico")
            add("https://www.google.com/s2/favicons?sz=128&domain=$host")
        }
    }
}

/**
 * Shows the icon of a source without leaving the row empty and without a network wait.
 *
 * - An icon saved by an earlier run is loaded at once, so icons still show with no Internet.
 * - Otherwise a letter avatar shows immediately, and the site icon is fetched once and saved.
 */
fun ImageView.loadSourceIcon(sourceId: Long, name: String, urls: List<String>) {
    val key = "source:$sourceId"
    val context = context
    val file = sourceIconFile(context, sourceId)
    loadingKey[this] = key

    if (file.isFile && file.length() > 0L) {
        load(file) { crossfade(false) }
        return
    }

    setImageDrawable(letterAvatar(context, name))
    if (urls.isEmpty()) return
    if (!inFlight.add(key)) return

    iconScope.launch {
        val bytes = downloadIcon(urls)
        val saved = bytes != null && saveIcon(file, bytes)
        withContext(Dispatchers.Main) {
            inFlight.remove(key)
            if (loadingKey[this@loadSourceIcon] != key) return@withContext
            if (saved) {
                load(file) { crossfade(false) }
            }
        }
    }
}

/** Where the icon of [sourceId] is kept between runs, so it shows without a network. */
fun sourceIconFile(context: Context, sourceId: Long): File =
    File(File(context.filesDir, ICON_DIR), "$sourceId.img")

private const val ICON_DIR = "source_icons"

private val iconScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private val inFlight: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

private val loadingKey = WeakHashMap<ImageView, String>()

private val avatarCache = LruCache<String, Drawable>(150)

private val iconClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
}

private fun downloadIcon(urls: List<String>): ByteArray? {
    urls.forEach { url ->
        val bytes = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android)")
                .build()
            iconClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val type = response.header("Content-Type").orEmpty()
                if (type.isNotEmpty() && !type.startsWith("image")) return@use null
                response.body?.bytes()?.takeIf { it.size > 64 }
            }
        }.getOrNull()
        if (bytes != null) return bytes
    }
    return null
}

private fun saveIcon(file: File, bytes: ByteArray): Boolean = runCatching {
    file.parentFile?.mkdirs()
    val temp = File(file.parentFile, "${file.name}.tmp")
    temp.writeBytes(bytes)
    temp.renameTo(file)
}.getOrDefault(false)

/** A round avatar with the first letter of [name], used when no icon is known yet. */
private fun letterAvatar(context: Context, name: String): Drawable {
    val key = name.ifBlank { "?" }
    avatarCache.get(key)?.let { return it }

    val size = 96
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AVATAR_COLORS[Math.floorMod(key.hashCode(), AVATAR_COLORS.size)]
    }
    canvas.drawCircle(size / 2f, size / 2f, size / 2f, circle)

    val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = size * 0.46f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val text = key.first().uppercase()
    val offset = -(letter.descent() + letter.ascent()) / 2f
    canvas.drawText(text, size / 2f, size / 2f + offset, letter)

    val drawable = BitmapDrawable(context.resources, bitmap)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
        drawable.setBounds(0, 0, size, size)
    }
    avatarCache.put(key, drawable)
    return drawable
}

private val AVATAR_COLORS = intArrayOf(
    0xFF5C6BC0.toInt(),
    0xFF26A69A.toInt(),
    0xFFEF6C00.toInt(),
    0xFF8E24AA.toInt(),
    0xFF43A047.toInt(),
    0xFFD81B60.toInt(),
    0xFF3949AB.toInt(),
    0xFF00897B.toInt(),
    0xFF6D4C41.toInt(),
    0xFF546E7A.toInt(),
)
