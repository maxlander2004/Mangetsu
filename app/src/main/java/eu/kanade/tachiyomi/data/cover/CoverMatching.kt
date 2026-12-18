package eu.kanade.tachiyomi.data.cover

import yokai.util.normalizedLevenshteinSimilarity

/** Pure title matching rules for finding the same title on another source or database. */
object CoverMatching {
    const val MIN_SIMILARITY = 0.92

    private val punctuation = Regex("[\\p{Punct}\\p{S}]")
    private val seasonWords = Regex("\\b(season|part|cour)\\s*\\d*\\b")
    private val spaces = Regex("\\s+")

    fun normalizeTitle(title: String): String {
        val lower = title.lowercase()
        val noSeason = seasonWords.replace(lower, " ")
        return spaces.replace(punctuation.replace(noSeason, " "), " ").trim()
    }

    fun titleKey(title: String): String = normalizeTitle(title).replace(" ", "")

    fun similarity(a: String, b: String): Double {
        val left = normalizeTitle(a)
        val right = normalizeTitle(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        if (left == right) return 1.0
        return normalizedLevenshteinSimilarity(left, right)
    }

    /**
     * @param candidateTitles title and alternative titles from the other source/database.
     * @param expectedTitles the title and alternative titles of the library title.
     * @param candidateAuthor author from the other source/database, if known.
     * @param expectedAuthor author of the library title, if known.
     * @return the best matching title and score, or null if it is not the same title.
     */
    fun match(
        candidateTitles: List<String>,
        expectedTitles: List<String>,
        candidateAuthor: String? = null,
        expectedAuthor: String? = null,
        threshold: Double = MIN_SIMILARITY,
    ): Match? {
        val expected = expectedTitles.filter { it.isNotBlank() }
        if (expected.isEmpty()) return null
        if (!authorsMatch(candidateAuthor, expectedAuthor)) return null
        var best: Match? = null
        for (candidate in candidateTitles.filter { it.isNotBlank() }) {
            for (wanted in expected) {
                val score = similarity(candidate, wanted)
                if (score >= threshold && (best == null || score > best!!.score)) {
                    best = Match(candidate, wanted, score)
                }
            }
        }
        return best
    }

    fun authorsMatch(candidateAuthor: String?, expectedAuthor: String?): Boolean {
        val left = candidateAuthor?.let(::normalizeTitle).orEmpty()
        val right = expectedAuthor?.let(::normalizeTitle).orEmpty()
        if (left.isEmpty() || right.isEmpty()) return true
        if (left == right || left.contains(right) || right.contains(left)) return true
        return normalizedLevenshteinSimilarity(left, right) >= 0.8
    }

    /** Rejects a novel or one-shot database entry when our title is a long series. */
    fun formatRejected(format: String?, isLongSeries: Boolean): Boolean {
        if (!isLongSeries) return false
        val value = format?.uppercase().orEmpty()
        return value.contains("NOVEL") || value.contains("ONE_SHOT") || value.contains("ONE-SHOT") || value.contains("ONE SHOT")
    }

    data class Match(val matchedTitle: String, val wantedTitle: String, val score: Double)
}
