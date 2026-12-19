package eu.kanade.tachiyomi.source.kotatsu

import java.net.UnknownHostException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceHealthStoreTest {

    @Test
    fun hostResolutionDoesNotMarkDownOnSingleFailure() {
        val e = UnknownHostException("Unable to resolve host example.com")
        assertFalse(SourceHealthStore.isSourceDown(e, networkAvailable = true))
    }

    @Test
    fun hostResolutionMarksDownWhenRepeatedStrict() {
        val e = UnknownHostException("Unable to resolve host example.com")
        assertTrue(SourceHealthStore.isSourceDown(e, networkAvailable = true, repeatedDnsFailure = true))
    }

    @Test
    fun hostResolutionDoesNotMarkDownWhenOffline() {
        val e = UnknownHostException("Unable to resolve host example.com")
        assertFalse(SourceHealthStore.isSourceDown(e, networkAvailable = false))
    }

    @Test
    fun http404MarksDown() {
        assertTrue(SourceHealthStore.isSourceDown(Exception("HTTP 404 Not Found"), networkAvailable = true))
    }

    @Test
    fun http410MarksDown() {
        assertTrue(SourceHealthStore.isSourceDown(Exception("HTTP 410 Gone"), networkAvailable = true))
    }

    @Test
    fun transientErrorsDoNotMarkDown() {
        assertFalse(SourceHealthStore.isSourceDown(Exception("Request timed out"), networkAvailable = true))
        assertFalse(SourceHealthStore.isSourceDown(Exception("HTTP 500 Internal Server Error"), networkAvailable = true))
        assertFalse(SourceHealthStore.isSourceDown(Exception("HTTP 503 Service Unavailable"), networkAvailable = true))
        assertFalse(SourceHealthStore.isSourceDown(Exception("Blocked by Cloudflare challenge"), networkAvailable = true))
        assertFalse(SourceHealthStore.isSourceDown(Exception("Connection closed"), networkAvailable = true))
    }

    @Test
    fun causeChainIsChecked() {
        val cause = Exception("HTTP 404 Not Found")
        val wrapper = Exception("wrapper", cause)
        assertTrue(SourceHealthStore.isSourceDown(wrapper, networkAvailable = true))
    }

    @Test
    fun otherCodesDoNotMarkDown() {
        assertFalse(SourceHealthStore.isSourceDown(Exception("HTTP 403 Forbidden"), networkAvailable = true))
        assertFalse(SourceHealthStore.isSourceDown(Exception("HTTP 429 Too Many Requests"), networkAvailable = true))
    }
}