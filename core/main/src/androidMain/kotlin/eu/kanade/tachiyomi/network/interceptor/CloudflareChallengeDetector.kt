package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Response

object CloudflareChallengeDetector {

    private val challengeCodes = setOf(403, 503)

    fun isChallenge(response: Response): Boolean {
        if (response.code !in challengeCodes) return false

        val server = response.header("Server").orEmpty().trim().lowercase()
        val mitigated = response.header("cf-mitigated").orEmpty().trim().lowercase()
        val body = runCatching { response.peekBody(256 * 1024).string() }.getOrDefault("")

        val challengeHeader = mitigated == "challenge"
        val challengeBody = body.contains("Just a moment", ignoreCase = true) ||
            body.contains("challenge-platform", ignoreCase = true) ||
            body.contains("cf-challenge", ignoreCase = true) ||
            body.contains("_cf_chl_opt", ignoreCase = true) ||
            body.contains("challenge-error-title", ignoreCase = true) ||
            body.contains("challenge-error-text", ignoreCase = true)

        // Server: cloudflare alone is not enough. Plain 403/503 responses from Cloudflare
        // (hotlink blocks, rate limits, geo blocks) must not start the WebView solver.
        return challengeHeader || challengeBody
    }

    fun isBlockedNotCloudflare(response: Response): Boolean {
        return response.code in challengeCodes && !isChallenge(response)
    }
}