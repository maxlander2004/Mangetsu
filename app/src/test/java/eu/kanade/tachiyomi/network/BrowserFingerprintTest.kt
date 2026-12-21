package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BrowserFingerprintTest {

    @Test
    fun blankOrNullVersionReturnsNull() {
        assertNull(BrowserFingerprint.buildMetadataOrNull(null))
        assertNull(BrowserFingerprint.buildMetadataOrNull(""))
        assertNull(BrowserFingerprint.buildMetadataOrNull("   "))
        assertNull(BrowserFingerprint.buildMetadataOrNull("no version here"))
        assertNull(BrowserFingerprint.buildMetadataOrNull("Chrome/"))
    }
}
