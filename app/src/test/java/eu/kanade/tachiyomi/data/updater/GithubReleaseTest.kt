package eu.kanade.tachiyomi.data.updater

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GithubReleaseTest {

    private fun asset(name: String) = GithubRelease.Assets("https://example.com/$name")

    private val assets = listOf(
        asset("Mangetsu-arm64-v8a-v1.10.19.apk"),
        asset("Mangetsu-armeabi-v7a-v1.10.19.apk"),
        asset("Mangetsu-x86-v1.10.19.apk"),
        asset("Mangetsu-x86_64-v1.10.19.apk"),
        asset("Mangetsu-universal-v1.10.19.apk"),
        asset("Mangetsu-v1.10.19.apk"),
        asset("checksums.txt"),
    )

    @Test
    fun `arm64 picks arm64 apk`() {
        assertEquals("https://example.com/Mangetsu-arm64-v8a-v1.10.19.apk",
            GithubRelease.selectDownloadLink(assets, "arm64-v8a"))
    }

    @Test
    fun `armeabi picks armeabi apk`() {
        assertEquals("https://example.com/Mangetsu-armeabi-v7a-v1.10.19.apk",
            GithubRelease.selectDownloadLink(assets, "armeabi-v7a"))
    }

    @Test
    fun `x86 picks x86 apk`() {
        assertEquals("https://example.com/Mangetsu-x86-v1.10.19.apk",
            GithubRelease.selectDownloadLink(assets, "x86"))
    }

    @Test
    fun `x86_64 picks x86_64 apk`() {
        assertEquals("https://example.com/Mangetsu-x86_64-v1.10.19.apk",
            GithubRelease.selectDownloadLink(assets, "x86_64"))
    }

    @Test
    fun `unknown abi falls back to universal apk`() {
        assertEquals("https://example.com/Mangetsu-universal-v1.10.19.apk",
            GithubRelease.selectDownloadLink(assets, "mips"))
    }

    @Test
    fun `universal missing falls back to first apk`() {
        val noUniversal = assets.filter { !it.downloadLink.contains("universal") }
        assertEquals("https://example.com/Mangetsu-arm64-v8a-v1.10.19.apk",
            GithubRelease.selectDownloadLink(noUniversal, "mips"))
    }

    @Test
    fun `never picks non-apk asset`() {
        val onlyTxt = listOf(asset("checksums.txt"))
        assertEquals("",
            GithubRelease.selectDownloadLink(onlyTxt, "mips"))
    }
}
