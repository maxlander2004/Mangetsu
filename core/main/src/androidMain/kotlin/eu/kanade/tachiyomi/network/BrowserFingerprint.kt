package eu.kanade.tachiyomi.network

import androidx.webkit.WebViewFeature
import co.touchlab.kermit.Logger

/**
 * Builds the optional `UserAgentMetadata` for a WebView. Returns null on any failure or when the
 * WebView does not support the feature, so callers can fall back to the plain WebView User-Agent.
 * This must never throw: metadata is only a cosmetic extra for Cloudflare client hints.
 */
object BrowserFingerprint {

    /**
     * @param webViewVersionOrUa a WebView package version name or a User-Agent string containing
     *   a Chrome/Chromium major version. Returns null when the version cannot be parsed.
     */
    fun buildMetadataOrNull(webViewVersionOrUa: String?): androidx.webkit.UserAgentMetadata? {
        return runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return null
            val source = webViewVersionOrUa?.trim().orEmpty()
            if (source.isBlank()) return null

            val major = Regex("Chrome/(\\d+)").find(source)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(\\d+)\\.\\d+").find(source)?.groupValues?.get(1)?.toIntOrNull()
                ?: return null
            if (major <= 0) return null

            val fullVersion = Regex("Chrome/(\\d+\\.\\d+\\.\\d+\\.\\d+)").find(source)?.groupValues?.get(1)
                ?: "$major.0.0.0"
            if (fullVersion.isBlank()) return null

            val brands = listOf(
                androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium").setMajorVersion(major.toString()).setFullVersion(fullVersion).build(),
                androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome").setMajorVersion(major.toString()).setFullVersion(fullVersion).build(),
            )
            // Guard: every field must be non-blank before build() (already ensured, but double-check).
            brands.forEach { bv ->
                require(bv.brand.isNotBlank() && bv.majorVersion.isNotBlank() && bv.fullVersion.isNotBlank())
            }

            androidx.webkit.UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(fullVersion)
                .setPlatform("Android")
                .setMobile(true)
                .build()
        }.onFailure { e ->
            Logger.w(e) { "BrowserFingerprint.buildMetadataOrNull failed" }
        }.getOrNull()
    }
}
