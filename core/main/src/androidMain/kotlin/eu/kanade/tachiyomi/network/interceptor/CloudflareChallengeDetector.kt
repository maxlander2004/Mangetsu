package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Response

object CloudflareChallengeDetector {

    private val challengeCodes = setOf(403, 503)

    fun isChallenge(response: Response): Boolean {
        if (response.code !in challengeCodes) return false
        if (isCloudflareBlock(response)) return false

        val mitigated = response.header("cf-mitigated").orEmpty().trim().lowercase()
        val body = runCatching { response.peekBody(512 * 1024).string() }.getOrDefault("")
        val lower = body.lowercase()

        val challengeHeader = mitigated == "challenge"
        val challengeBody = lower.contains("just a moment") ||
            lower.contains("performing security verification") ||
            lower.contains("verifying you are human") ||
            lower.contains("verify you are human") ||
            lower.contains("checking your browser") ||
            lower.contains("enable javascript and cookies to continue") ||
            lower.contains("challenge-platform") ||
            lower.contains("cf-challenge") ||
            lower.contains("_cf_chl_opt") ||
            lower.contains("challenge-error-title") ||
            lower.contains("challenge-error-text")

        // Server: cloudflare alone is not enough. Plain 403/503 responses from Cloudflare
        // (hotlink blocks, rate limits, geo blocks) must not start the WebView solver.
        return challengeHeader || challengeBody
    }

    /** Cloudflare's "Sorry, you have been blocked" firewall page. It is not a solvable captcha. */
    fun isCloudflareBlock(response: Response): Boolean {
        if (response.code !in challengeCodes) return false
        val lower = runCatching { response.peekBody(512 * 1024).string() }.getOrDefault("").lowercase()
        return lower.contains("sorry, you have been blocked") ||
            lower.contains("why have i been blocked") ||
            (lower.contains("attention required!") && lower.contains("cloudflare"))
    }

    fun isBlockedNotCloudflare(response: Response): Boolean {
        return response.code in challengeCodes && !isChallenge(response) && !isCloudflareBlock(response)
    }
}
