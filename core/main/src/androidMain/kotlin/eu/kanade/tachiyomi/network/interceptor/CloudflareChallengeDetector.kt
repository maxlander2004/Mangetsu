package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Response

object CloudflareChallengeDetector {

    private val challengeCodes = setOf(403, 503)

    fun isChallenge(response: Response): Boolean {
        if (response.code !in challengeCodes) return false

        val server = response.header("Server").orEmpty().trim().lowercase()
        val mitigated = response.header("cf-mitigated").orEmpty().trim().lowercase()
        val body = runCatching { response.peekBody(256 * 1024).string() }.getOrDefault("")

        val cloudflareServer = server == "cloudflare" || server == "cloudflare-nginx" ||
            server.startsWith("cloudflare")
        val challengeHeader = mitigated == "challenge"
        val challengeBody = body.contains("Just a moment", ignoreCase = true) ||
            body.contains("challenge-platform", ignoreCase = true) ||
            body.contains("cf-challenge", ignoreCase = true) ||
            body.contains("_cf_chl_opt", ignoreCase = true)

        return cloudflareServer || challengeHeader || challengeBody
    }

    fun isBlockedNotCloudflare(response: Response): Boolean {
        return response.code in challengeCodes && !isChallenge(response)
    }
}