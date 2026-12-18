package eu.kanade.tachiyomi.data.library

/**
 * Per-source circuit breaker for a library refresh. Pure logic, no Android types.
 */
class LibraryUpdateCircuitBreaker(
    private val pauseThreshold: Int = 5,
    private val stopRatio: Double = 0.7,
) {

    data class State(
        var consecutiveFailures: Int = 0,
        var total: Int = 0,
        var failed: Int = 0,
        var paused: Boolean = false,
        var stopped: Boolean = false,
    )

    private val states = linkedMapOf<Long, State>()

    fun state(sourceId: Long): State = states.getOrPut(sourceId) { State() }

    fun recordVisit(sourceId: Long) {
        state(sourceId).total += 1
    }

    fun recordSuccess(sourceId: Long) {
        state(sourceId).consecutiveFailures = 0
    }

    /** Returns true when the source was just paused. */
    fun recordFailure(sourceId: Long, message: String?): Boolean {
        val s = state(sourceId)
        s.failed += 1
        if (isFailure(message)) {
            s.consecutiveFailures += 1
        } else {
            s.consecutiveFailures = 0
        }
        if (!s.paused && s.consecutiveFailures >= pauseThreshold) {
            s.paused = true
            return true
        }
        return false
    }

    fun shouldStop(sourceId: Long): Boolean {
        val s = state(sourceId)
        if (s.total <= 0) return false
        return s.failed.toDouble() / s.total.toDouble() > stopRatio
    }

    fun markStopped(sourceId: Long) {
        state(sourceId).stopped = true
    }

    companion object {
        fun isFailure(message: String?): Boolean {
            val m = message.orEmpty()
            return m.contains("timeout", ignoreCase = true) ||
                m.contains("connection", ignoreCase = true) ||
                m.contains("ConnectException", ignoreCase = true) ||
                m.contains("refused", ignoreCase = true) ||
                m.contains("403") || m.contains("429")
        }
    }
}
