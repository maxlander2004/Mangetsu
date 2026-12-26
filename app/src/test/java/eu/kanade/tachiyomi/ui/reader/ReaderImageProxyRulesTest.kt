package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderImageProxyRulesTest {

    @Test
    fun `proxy url wraps original url`() {
        val original = "https://example.com/page 1.jpg"
        val proxied = ReaderImageProxyRules.proxyUrl(original)
        assertTrue(proxied.startsWith("https://wsrv.nl/?url="))
        assertTrue(proxied.endsWith("&we"))
    }

    @Test
    fun `proxy is disabled for custom headers`() {
        assertFalse(ReaderImageProxyRules.shouldUseProxy(hasCustomHeaders = true))
        assertTrue(ReaderImageProxyRules.shouldUseProxy(hasCustomHeaders = false))
    }

    @Test
    fun `plain image urls are accepted`() {
        assertTrue(ReaderImageProxyRules.isPlainImageUrl("https://example.com/a.jpg"))
        assertFalse(ReaderImageProxyRules.isPlainImageUrl("data:image/png;base64,abc"))
    }
}