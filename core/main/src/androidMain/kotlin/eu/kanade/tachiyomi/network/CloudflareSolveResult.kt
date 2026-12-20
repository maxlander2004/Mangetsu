package eu.kanade.tachiyomi.network

/**
 * Typed result of a Cloudflare verification attempt.
 *
 * Only [TIMED_OUT_AUTO], [TIMED_OUT_MANUAL] and [BLOCKED_BY_CLOUDFLARE]
 * count as failures for the host circuit breaker.
 */
sealed class CloudflareSolveResult {
    object SOLVED_AUTO : CloudflareSolveResult()
    object SOLVED_MANUAL : CloudflareSolveResult()
    object USER_CANCELLED : CloudflareSolveResult()
    object REQUEST_CANCELLED : CloudflareSolveResult()
    object TIMED_OUT_AUTO : CloudflareSolveResult()
    object TIMED_OUT_MANUAL : CloudflareSolveResult()

    /** The page shows a challenge that needs a human tap (a checkbox or "Verify you are human"). */
    object NEEDS_USER : CloudflareSolveResult()
    data class PAGE_ERROR(val code: Int) : CloudflareSolveResult()
    object BLOCKED_BY_CLOUDFLARE : CloudflareSolveResult()

    val isSolved: Boolean
        get() = this is SOLVED_AUTO || this is SOLVED_MANUAL

    val countsAsFailure: Boolean
        get() = this === TIMED_OUT_AUTO || this === TIMED_OUT_MANUAL || this === BLOCKED_BY_CLOUDFLARE

    fun toLogToken(): String = when (this) {
        SOLVED_AUTO -> "SOLVED_AUTO"
        SOLVED_MANUAL -> "SOLVED_MANUAL"
        USER_CANCELLED -> "USER_CANCELLED"
        REQUEST_CANCELLED -> "REQUEST_CANCELLED"
        TIMED_OUT_AUTO -> "TIMED_OUT_AUTO"
        TIMED_OUT_MANUAL -> "TIMED_OUT_MANUAL"
        NEEDS_USER -> "NEEDS_USER"
        is PAGE_ERROR -> "PAGE_ERROR(${code})"
        BLOCKED_BY_CLOUDFLARE -> "BLOCKED_BY_CLOUDFLARE"
    }
}
