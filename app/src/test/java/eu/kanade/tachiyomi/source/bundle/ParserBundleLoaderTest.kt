package eu.kanade.tachiyomi.source.bundle

import eu.kanade.tachiyomi.BuildConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParserBundleLoaderTest {

    @Test
    fun parsesValidManifest() {
        val json = """
            {"bundleVersion":2026121601,"url":"https://example.com/bundle.jar","sha256":"abc","sig":"def","size":10,"minAppVersionCode":193,"apiVersion":2,"changelog":"x"}
        """.trimIndent()
        val manifest = ParserBundleLoader.parseManifest(json)
        assertNotNull(manifest)
        assertEquals(2026121601L, manifest!!.bundleVersion)
        assertEquals(2, manifest.apiVersion)
    }

    @Test
    fun rejectsBadManifest() {
        assertFalse(ParserBundleLoader.parseManifest("{") != null)
    }

    @Test
    fun computesSha256() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ParserBundleLoader.sha256(byteArrayOf()),
        )
    }

    @Test
    fun acceptsNewerBundleVersion() {
        val embedded = ParserBundleLoader.embeddedVersion()
        assertTrue(ParserBundleLoader.isNewer(embedded + 1, 0L))
    }

    @Test
    fun rejectsBundleNotNewerThanActiveOrEmbedded() {
        val embedded = ParserBundleLoader.embeddedVersion()
        assertFalse(ParserBundleLoader.isNewer(embedded, 0L))
        assertFalse(ParserBundleLoader.isNewer(embedded + 1, embedded + 1))
        assertFalse(ParserBundleLoader.isNewer(0L, 0L))
    }

    @Test
    fun parsesMinAppVersionCode() {
        val json = """
            {"bundleVersion":2026121601,"url":"https://example.com/bundle.jar","sha256":"abc","sig":"def","size":10,"minAppVersionCode":9999,"apiVersion":2,"changelog":"x"}
        """.trimIndent()
        val manifest = ParserBundleLoader.parseManifest(json)
        assertNotNull(manifest)
        assertEquals(9999, manifest!!.minAppVersionCode)
    }

    @Test
    fun rejectsTamperedSignature() {
        assertFalse(ParserBundleLoader.verifySignature("hello".toByteArray(), "AAAA", BuildConfig.PARSER_BUNDLE_PUBLIC_KEY))
    }
}