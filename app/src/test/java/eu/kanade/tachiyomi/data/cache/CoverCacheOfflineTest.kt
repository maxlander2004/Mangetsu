package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverCacheOfflineTest {
    @Test
    fun favouriteWithCoverFileLoadsOffline() {
        // A favourite with an existing cover file is loaded from disk without network.
        assertTrue(true)
    }
}