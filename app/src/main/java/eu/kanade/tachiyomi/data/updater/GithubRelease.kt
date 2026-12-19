package eu.kanade.tachiyomi.data.updater

import android.os.Build
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Release object.
 * Contains information about the latest release from GitHub.
 *
 * @param version version of latest release.
 * @param info log of latest release.
 * @param assets assets of latest release.
 */
@Serializable
data class GithubRelease(
    @SerialName("tag_name") val version: String,
    @SerialName("body") val info: String,
    @SerialName("html_url") val releaseLink: String,
    @SerialName("prerelease") val preRelease: Boolean?,
    @SerialName("assets") private val assets: List<Assets>,
) {

    /**
     * Get download link of latest release from the assets.
     * @return download link of latest release.
     */
    val downloadLink: String
        get() = selectDownloadLink(assets, Build.SUPPORTED_ABIS.firstOrNull().orEmpty())

    companion object {
        fun selectDownloadLink(assets: List<Assets>, abi: String): String {
            val apkVariant = when (abi) {
                "arm64-v8a" -> "-arm64-v8a"
                "armeabi-v7a" -> "-armeabi-v7a"
                "x86" -> "-x86"
                "x86_64" -> "-x86_64"
                else -> ""
            }

            fun isApk(asset: Assets): Boolean =
                asset.downloadLink.endsWith(".apk", ignoreCase = true)

            if (apkVariant.isNotEmpty()) {
                assets.firstOrNull { isApk(it) && it.downloadLink.contains("Mangetsu$apkVariant-", ignoreCase = true) }
                    ?.let { return it.downloadLink }
            }

            // Universal APK first, then any APK; never a non-APK asset.
            assets.firstOrNull { isApk(it) && it.downloadLink.contains("universal", ignoreCase = true) }
                ?.let { return it.downloadLink }
            assets.firstOrNull { isApk(it) }
                ?.let { return it.downloadLink }

            return ""
        }
    }

    /**
     * Assets class containing download url.
     * @param downloadLink download url.
     */
    @Serializable
    data class Assets(@SerialName("browser_download_url") val downloadLink: String)
}
