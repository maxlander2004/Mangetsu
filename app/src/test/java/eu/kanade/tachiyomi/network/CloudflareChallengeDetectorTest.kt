package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeDetector
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareChallengeDetectorTest {

    @Test
    fun detectsCloudflareChallengeFromHeader() {
        val response = Response.Builder()
            .code(403)
            .message("Forbidden")
            .request(okhttp3.Request.Builder().url("https://example.com/").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .header("Server", "cloudflare")
            .header("cf-mitigated", "challenge")
            .build()

        assertTrue(CloudflareChallengeDetector.isChallenge(response))
    }

    @Test
    fun detectsChallengeFromBody() {
        val response = Response.Builder()
            .code(503)
            .message("Service Unavailable")
            .request(okhttp3.Request.Builder().url("https://example.com/").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .header("Server", "cloudflare")
            .body("Just a moment... challenge-platform".toResponseBody("text/html".toMediaTypeOrNull()))
            .build()

        assertTrue(CloudflareChallengeDetector.isChallenge(response))
    }

    @Test
    fun doesNotTreatPlainForbiddenAsChallenge() {
        val response = Response.Builder()
            .code(403)
            .message("Forbidden")
            .request(okhttp3.Request.Builder().url("https://example.com/").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .header("Server", "nginx")
            .body("Forbidden".toResponseBody("text/html".toMediaTypeOrNull()))
            .build()

        assertFalse(CloudflareChallengeDetector.isChallenge(response))
        assertTrue(CloudflareChallengeDetector.isBlockedNotCloudflare(response))
    }
}