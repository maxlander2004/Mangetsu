package eu.kanade.tachiyomi.data.cover

enum class CoverStep(val label: String) {
    OWN_SOURCE("own source"),
    FRESH_DETAILS("own source after refresh"),
    OTHER_SOURCE("other sources"),
    DATABASE("databases"),
}

data class CoverCandidate(
    val url: String,
    val sourceName: String,
    val origin: String,
    val matchedTitle: String,
    val score: Double,
    val step: CoverStep,
    val sourceId: Long? = null,
)

/** Typed result of applying a chosen cover, so the UI can show why it failed. */
sealed class CoverApplyResult {
    data object Saved : CoverApplyResult()
    data class Failed(val reason: CoverApplyFailure) : CoverApplyResult()
}

enum class CoverApplyFailure {
    SOURCE_NOT_FOUND,
    HTTP,
    NOT_IMAGE,
    DECODE_FAILED,
    TOO_SMALL,
    INVALID,
    TIMEOUT,
    WRITE_FAILED,
    NETWORK,
}

data class CoverLookupResult(
    val url: String?,
    val matchedTitle: String?,
    val score: Double,
)

object CoverOrigins {
    const val SOURCE = "source"
    const val CUSTOM = "custom"
    fun otherSource(name: String) = "other_source:$name"
}
