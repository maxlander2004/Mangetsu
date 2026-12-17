package eu.kanade.tachiyomi.source.bundle

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import dalvik.system.DexClassLoader
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.NetworkHelper
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.koitharu.kotatsu.parsers.DirectParsersAccess
import org.koitharu.kotatsu.parsers.ParsersApi
import org.koitharu.kotatsu.parsers.ParsersBundle
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@OptIn(DirectParsersAccess::class)
object ParserBundleLoader {

    private const val PREFS = "parser_bundle"
    private const val KEY_ACTIVE_VERSION = "active_bundle_version"
    private const val KEY_BAD_VERSIONS = "bad_bundle_versions"
    private const val KEY_LOADING_VERSION = "loading_bundle_version"
    private const val KEY_LAST_CHECK = "last_check_time"
    private const val BUNDLE_CLASS = "org.koitharu.kotatsu.parsers.core.ParsersBundleImpl"

    data class Manifest(
        val bundleVersion: Long,
        val url: String,
        val sha256: String,
        val sig: String,
        val size: Long,
        val minAppVersionCode: Int,
        val apiVersion: Int,
        val changelog: String = "",
    )

    data class Status(
        val activeVersion: Long,
        val embeddedVersion: Long,
        val isDownloaded: Boolean,
        val pendingVersion: Long,
        val lastCheckTime: Long,
    )

    data class LoadResult(
        val bundle: ParsersBundle?,
        val version: Long,
        val changed: Boolean,
        val error: String? = null,
    )

    fun bundlesRoot(context: Context): File = File(context.filesDir, "parser_bundles").apply { mkdirs() }

    fun versionDir(context: Context, version: Long): File = File(bundlesRoot(context), version.toString()).apply { mkdirs() }

    fun currentVersion(context: Context): Long =
        prefs(context).getLong(KEY_ACTIVE_VERSION, 0L)

    fun embeddedVersion(): Long = org.koitharu.kotatsu.parsers.core.ParsersBundleImpl.version

    fun lastCheckTime(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECK, 0L)

    fun markChecked(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    /** A stored bundle that is newer than the active one and is not marked bad. */
    fun pendingVersion(context: Context): Long {
        val active = currentVersion(context)
        return bundlesRoot(context).listFiles()
            ?.mapNotNull { it.name.toLongOrNull() }
            ?.filter { it > active && !isBad(context, it) }
            ?.maxOrNull()
            ?: 0L
    }

    fun status(context: Context): Status {
        val active = currentVersion(context)
        return Status(
            activeVersion = active,
            embeddedVersion = embeddedVersion(),
            isDownloaded = active > 0L,
            pendingVersion = pendingVersion(context),
            lastCheckTime = lastCheckTime(context),
        )
    }

    fun isNewer(candidate: Long, active: Long): Boolean =
        candidate > 0L && candidate > active && candidate > embeddedVersion()

    fun isBad(context: Context, version: Long): Boolean =
        prefs(context).getStringSet(KEY_BAD_VERSIONS, emptySet())?.contains(version.toString()) == true

    fun markBad(context: Context, version: Long) {
        val values = prefs(context).getStringSet(KEY_BAD_VERSIONS, emptySet())?.toMutableSet() ?: mutableSetOf()
        values.add(version.toString())
        prefs(context).edit().putStringSet(KEY_BAD_VERSIONS, values).apply()
        if (currentVersion(context) == version) {
            prefs(context).edit().remove(KEY_ACTIVE_VERSION).apply()
        }
    }

    fun markLoading(context: Context, version: Long) {
        prefs(context).edit().putLong(KEY_LOADING_VERSION, version).apply()
    }

    fun clearLoading(context: Context) {
        prefs(context).edit().remove(KEY_LOADING_VERSION).apply()
    }

    fun crashLoopVersion(context: Context): Long =
        prefs(context).getLong(KEY_LOADING_VERSION, 0L)

    fun parseManifest(json: String): Manifest? = runCatching {
        val obj = JSONObject(json)
        Manifest(
            bundleVersion = obj.getLong("bundleVersion"),
            url = obj.getString("url"),
            sha256 = obj.getString("sha256"),
            sig = obj.getString("sig"),
            size = obj.getLong("size"),
            minAppVersionCode = obj.getInt("minAppVersionCode"),
            apiVersion = obj.getInt("apiVersion"),
            changelog = obj.optString("changelog", ""),
        )
    }.getOrNull()

    fun verifySignature(bytes: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean = runCatching {
        verifySignatureWithKey(
            bytes,
            signatureBase64,
            publicKeyBase64,
            usePlatform = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )
    }.getOrDefault(false)

    /** Verifies with the platform Ed25519 API (API 33+) or the pure-Kotlin fallback (API < 33). */
    internal fun verifySignatureWithKey(
        bytes: ByteArray,
        signatureBase64: String,
        publicKeyBase64: String,
        usePlatform: Boolean,
    ): Boolean = runCatching {
        val rawKey = Base64.getDecoder().decode(publicKeyBase64)
        val sig = Base64.getDecoder().decode(signatureBase64)
        if (rawKey.size != 32 || sig.size != 64) return false
        if (usePlatform && verifyEd25519Platform(bytes, sig, rawKey)) return true
        Ed25519Verifier.verify(bytes, sig, rawKey)
    }.getOrDefault(false)

    internal fun verifyEd25519Platform(bytes: ByteArray, sig: ByteArray, rawKey: ByteArray): Boolean = runCatching {
        val prefix = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        )
        val keySpec = X509EncodedKeySpec(prefix + rawKey)
        val publicKey = KeyFactory.getInstance("Ed25519").generatePublic(keySpec)
        val signature = Signature.getInstance("Ed25519")
        signature.initVerify(publicKey)
        signature.update(bytes)
        signature.verify(sig)
    }.getOrDefault(false)

    fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifyManifest(manifest: Manifest, bytes: ByteArray): Boolean {
        if (manifest.bundleVersion <= 0L) return false
        if (manifest.url.isBlank()) return false
        if (manifest.size != bytes.size.toLong()) return false
        if (!manifest.sha256.equals(sha256(bytes), ignoreCase = true)) return false
        if (manifest.apiVersion != ParsersApi.VERSION) return false
        if (manifest.minAppVersionCode > BuildConfig.VERSION_CODE) return false
        if (!verifySignature(bytes, manifest.sig, BuildConfig.PARSER_BUNDLE_PUBLIC_KEY)) return false
        return true
    }

    fun loadDownloaded(context: Context, version: Long): ParsersBundle? {
        if (version <= 0L || isBad(context, version)) return null
        if (crashLoopVersion(context) == version) {
            markBad(context, version)
            clearLoading(context)
            return null
        }
        val dir = versionDir(context, version)
        val jar = File(dir, "mangetsu-parsers.jar")
        val manifestFile = File(dir, "manifest.json")
        if (!jar.exists() || !manifestFile.exists()) {
            markBad(context, version)
            return null
        }
        val manifest = parseManifest(manifestFile.readText()) ?: return null
        if (manifest.bundleVersion != version) return null
        val bytes = runCatching { jar.readBytes() }.getOrNull() ?: return null
        if (!verifyManifest(manifest, bytes)) {
            markBad(context, version)
            return null
        }
        markLoading(context, version)
        val instance = try {
            jar.setReadOnly()
            val optDir = File(dir, "oat").apply { mkdirs() }
            val loader = DexClassLoader(jar.absolutePath, optDir.absolutePath, null, context.classLoader)
            val cls = loader.loadClass(BUNDLE_CLASS)
            val loaded = cls.getDeclaredField("INSTANCE").get(null) as? ParsersBundle
            loaded?.takeIf { it.apiVersion == ParsersApi.VERSION && it.sources.isNotEmpty() }
        } catch (e: Throwable) {
            null
        }
        if (instance == null) {
            clearLoading(context)
            markBad(context, version)
            return null
        }
        clearLoading(context)
        prefs(context).edit().putLong(KEY_ACTIVE_VERSION, version).apply()
        runCatching { deleteOtherVersions(context, version) }
        return instance
    }

    fun deleteOtherVersions(context: Context, keepVersion: Long) {
        bundlesRoot(context).listFiles()?.forEach { dir ->
            val version = dir.name.toLongOrNull()
            if (version != null && version != keepVersion) {
                dir.deleteRecursively()
            }
        }
    }

    fun loadOnStartup(context: Context): ParsersBundle {
        val active = currentVersion(context)
        if (active > 0L) {
            loadDownloaded(context, active)?.let { bundle ->
                ParserBundleHolder.set(bundle)
                return bundle
            }
        }
        ParserBundleHolder.reset()
        clearLoading(context)
        return ParserBundleHolder.bundle
    }

    suspend fun downloadAndStore(context: Context, manifest: Manifest): LoadResult = withContext(Dispatchers.IO) {
        if (manifest.bundleVersion <= currentVersion(context)) {
            return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "Already up to date")
        }
        if (isBad(context, manifest.bundleVersion)) {
            return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "Bundle is marked bad")
        }
        val client = Injekt.get<NetworkHelper>().client
        val request = okhttp3.Request.Builder().url(manifest.url).build()
        val bytes = try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "HTTP ${response.code}")
                response.body?.bytes() ?: return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "Empty response")
            }
        } catch (e: Exception) {
            return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, e.message ?: "Download failed")
        }
        if (!verifyManifest(manifest, bytes)) {
            markBad(context, manifest.bundleVersion)
            return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "Verification failed")
        }
        val dir = versionDir(context, manifest.bundleVersion)
        File(dir, "mangetsu-parsers.jar").writeBytes(bytes)
        File(dir, "manifest.json").writeText(org.json.JSONObject().apply {
            put("bundleVersion", manifest.bundleVersion)
            put("url", manifest.url)
            put("sha256", manifest.sha256)
            put("sig", manifest.sig)
            put("size", manifest.size)
            put("minAppVersionCode", manifest.minAppVersionCode)
            put("apiVersion", manifest.apiVersion)
            put("changelog", manifest.changelog)
        }.toString())
        File(dir, "mangetsu-parsers.jar").setReadOnly()
        LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, true)
    }

    suspend fun checkForUpdate(context: Context): LoadResult = withContext(Dispatchers.IO) {
        val url = BuildConfig.PARSER_BUNDLE_MANIFEST_URL
        if (url.isBlank()) {
            return@withContext LoadResult(ParserBundleHolder.bundle, currentVersion(context), false, "No manifest URL")
        }
        val client = Injekt.get<NetworkHelper>().client
        val manifest = try {
            client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext LoadResult(ParserBundleHolder.bundle, currentVersion(context), false, "HTTP ${response.code}")
                }
                parseManifest(response.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            return@withContext LoadResult(ParserBundleHolder.bundle, currentVersion(context), false, e.message ?: "Check failed")
        } ?: return@withContext LoadResult(ParserBundleHolder.bundle, currentVersion(context), false, "Bad manifest")
        if (!isNewer(manifest.bundleVersion, currentVersion(context))) {
            return@withContext LoadResult(ParserBundleHolder.bundle, manifest.bundleVersion, false, "Up to date")
        }
        downloadAndStore(context, manifest)
    }

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}