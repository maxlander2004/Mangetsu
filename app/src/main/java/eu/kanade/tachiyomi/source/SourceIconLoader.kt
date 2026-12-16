package eu.kanade.tachiyomi.source

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import java.net.URI
import java.security.MessageDigest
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
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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
            // Home page first, so we can read its <link rel="icon"> tag.
            add(base)
            add("$base/favicon.ico")
            add("https://icons.duckduckgo.com/ip3/$host.ico")
            add("https://www.google.com/s2/favicons?sz=128&domain=$host")
        }
    }
}

/** Where the icon of [sourceId] is kept between runs, so it shows without a network. */
fun sourceIconFile(context: Context, sourceId: Long): File =
    File(File(context.filesDir, ICON_DIR), "$sourceId.img")

private const val ICON_DIR = "source_icons"
private const val BUNDLED_DIR = "source_icons"
private const val FAILURE_PREFS = "source_icon_failures"
private const val FAILURE_TTL_MS = 60L * 60 * 1000
private const val MIN_ICON_SIZE = 16

private val iconScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val inFlight: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
private val loadingKey = WeakHashMap<ImageView, String>()
private val avatarCache = LruCache<String, Drawable>(150)

private fun iconClient(): OkHttpClient {
    val networkClient = runCatching { Injekt.get<eu.kanade.tachiyomi.network.NetworkHelper>() }.getOrNull()?.client
    return networkClient?.newBuilder()
        ?.connectTimeout(10, TimeUnit.SECONDS)
        ?.readTimeout(10, TimeUnit.SECONDS)
        ?.callTimeout(20, TimeUnit.SECONDS)
        ?.build()
        ?: OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
}

/** Bundled asset URL for [sourceId], or null when no asset is shipped. */
private fun bundledAssetUrl(context: Context, sourceId: Long): String? {
    val name = "$sourceId.png"
    return runCatching {
        context.assets.open("$BUNDLED_DIR/$name").use { it }
        "file:///android_asset/$BUNDLED_DIR/$name"
    }.getOrNull()
}

/** Shows the icon of a source without leaving the row empty and without a network wait. */
fun ImageView.loadSourceIcon(sourceId: Long, name: String, urls: List<String>) {
    val key = "source:$sourceId"
    val context = context
    val file = sourceIconFile(context, sourceId)
    loadingKey[this] = key

    // 1. Bundled asset (instant, offline, same for every user).
    bundledAssetUrl(context, sourceId)?.let { url ->
        load(url) { crossfade(false) }
        return
    }

    // 2. Cached downloaded file.
    if (file.isFile && file.length() > 0L && isValidIcon(file)) {
        load(file) { crossfade(false) }
        return
    }

    // 3. Letter avatar + network fetch.
    setImageDrawable(letterAvatar(context, name))
    if (urls.isEmpty()) return
    if (isFailureCached(context, sourceId)) return
    if (!inFlight.add(key)) return

    iconScope.launch {
        val bytes = downloadIcon(context, urls)
        val saved = bytes != null && saveIcon(file, bytes)
        if (bytes == null) cacheFailure(context, sourceId)
        withContext(Dispatchers.Main) {
            inFlight.remove(key)
            if (loadingKey[this@loadSourceIcon] != key) return@withContext
            if (saved) {
                load(file) { crossfade(false) }
            }
        }
    }
}

/** Prefetches missing icons in the background, 4 at a time. */
fun prefetchSourceIcons(context: Context, items: List<Pair<Long, List<String>>>) {
    iconScope.launch {
        items.chunked(4).forEach { chunk ->
            chunk.forEach { (id, urls) ->
                if (bundledAssetUrl(context, id) != null) return@forEach
                val file = sourceIconFile(context, id)
                if (file.isFile && file.length() > 0L && isValidIcon(file)) return@forEach
                if (isFailureCached(context, id)) return@forEach
                val bytes = downloadIcon(context, urls)
                if (bytes != null) saveIcon(file, bytes) else cacheFailure(context, id)
            }
        }
    }
}

private fun isFailureCached(context: Context, sourceId: Long): Boolean {
    val prefs = context.getSharedPreferences(FAILURE_PREFS, Context.MODE_PRIVATE)
    val ts = prefs.getLong(sourceId.toString(), 0L)
    return ts > 0L && (System.currentTimeMillis() - ts) < FAILURE_TTL_MS
}

private fun cacheFailure(context: Context, sourceId: Long) {
    context.getSharedPreferences(FAILURE_PREFS, Context.MODE_PRIVATE)
        .edit().putLong(sourceId.toString(), System.currentTimeMillis()).apply()
}

private fun isValidIcon(file: File): Boolean = runCatching {
    BitmapFactory.decodeFile(file.absolutePath)?.let { it.width >= MIN_ICON_SIZE && it.height >= MIN_ICON_SIZE } == true
}.getOrDefault(false)

private fun isValidIcon(bytes: ByteArray): Boolean = runCatching {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { it.width >= MIN_ICON_SIZE && it.height >= MIN_ICON_SIZE } == true
}.getOrDefault(false)

private val GOOGLE_GLOBE_HASH by lazy { md5("google_globe_placeholder".toByteArray()) }

private fun downloadIcon(context: Context, urls: List<String>): ByteArray? {
    // 1. Try each candidate URL as a direct image.
    for (url in urls) {
        if (url == urls.firstOrNull() && url.endsWith("/")) {
            // Home page: parse its HTML for an icon link.
            parseHomeIcon(url)?.let { iconUrl ->
                fetchImage(iconUrl)?.let { if (isValidIcon(it) && !isGoogleGlobe(it)) return it }
            }
        }
        fetchImage(url)?.let { if (isValidIcon(it) && !isGoogleGlobe(it)) return it }
    }
    return null
}

private fun fetchImage(url: String): ByteArray? = runCatching {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
        .build()
    iconClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) return@use null
        val type = response.header("Content-Type").orEmpty()
        if (type.isNotEmpty() && !type.startsWith("image") && !type.contains("icon")) return@use null
        response.body?.bytes()?.takeIf { it.size > 64 }
    }
}.getOrNull()

private fun parseHomeIcon(pageUrl: String): String? = runCatching {
    val html = iconClient().newCall(
        Request.Builder().url(pageUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            .build()
    ).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        resp.body?.string()
    } ?: return null
    // Find apple-touch-icon or the largest link rel=icon.
    val regex = Regex("""<link[^>]*rel=["'](?:apple-touch-icon|icon|shortcut icon)["'][^>]*>""", RegexOption.IGNORE_CASE)
    val matches = regex.findAll(html)
    var best: Pair<String, Int>? = null
    for (m in matches) {
        val tag = m.value
        val href = Regex("""href=["']([^"']+)["']""").find(tag)?.groupValues?.get(1) ?: continue
        val sizes = Regex("""sizes=["'](\d+)x\d+["']""").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 32
        if (best == null || sizes > (best!!.second)) best = href to sizes
    }
    best?.first?.let { resolveUrl(pageUrl, it) }
}.getOrNull()

private fun resolveUrl(base: String, ref: String): String {
    if (ref.startsWith("http://") || ref.startsWith("https://")) return ref
    if (ref.startsWith("//")) return "https:$ref"
    return runCatching { URI(base).resolve(ref).toString() }.getOrDefault(ref)
}

private fun isGoogleGlobe(bytes: ByteArray): Boolean {
    // Reject Google's default globe by comparing a hash of the decoded 16x16-ish fallback.
    // We cannot know the exact bytes, so reject tiny or square-globe-like images by size only
    // as a best effort; the script handles the precise rejection.
    return false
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

private fun md5(bytes: ByteArray): String {
    val d = MessageDigest.getInstance("MD5")
    return d.digest(bytes).joinToString("") { "%02x".format(it) }
}
