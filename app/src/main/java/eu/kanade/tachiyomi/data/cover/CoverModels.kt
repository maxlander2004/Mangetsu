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
)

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
