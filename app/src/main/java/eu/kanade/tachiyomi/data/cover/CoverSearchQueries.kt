package eu.kanade.tachiyomi.data.cover

/**
 * Pure helpers for the manual "Find cover from other sources" screen.
 *
 * The user can edit the search words, so these functions only propose text. They never
 * talk to a source.
 */
object CoverSearchQueries {

    private val suffixSeparators = listOf(" - ", " – ", " — ", ": ", " : ", " | ", "|")

    /** The words actually sent to a source: the edited query, or the title when it is blank. */
    fun effectiveQuery(query: String, title: String): String {
        val clean = query.trim()
        return if (clean.isNotBlank()) clean else title.trim()
    }

    /** Keeps only the sources whose key is selected. Pure, so the choice can be tested. */
    fun <T> selectedSources(all: List<T>, selected: Set<String>, key: (T) -> String): List<T> =
        all.filter { key(it) in selected }

    /** The title without the text after ":" or "-" (for example a subtitle). */
    fun titleWithoutSuffix(title: String): String? {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return null
        val cut = suffixSeparators
            .mapNotNull { separator -> trimmed.indexOf(separator).takeIf { it > 0 }?.let { trimmed.substring(0, it) } }
            .minByOrNull { it.length }
            ?: return null
        return cut.trim().takeIf { it.isNotBlank() && it.length >= 3 }
    }

    /** A short version of the title: the first [count] words. */
    fun firstWords(title: String, count: Int = 3): String? {
        val words = title.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size <= count) return null
        return words.take(count).joinToString(" ")
    }

    /**
     * Search variants for the automatic relaxed search, in priority order:
     * the title, alternative titles, the title without its subtitle, and a short version.
     */
    fun variants(title: String, altTitles: List<String>, max: Int = 3): List<String> {
        val result = LinkedHashSet<String>()
        fun add(value: String?) {
            val clean = value?.trim()?.takeIf { it.isNotBlank() } ?: return
            if (result.none { it.equals(clean, ignoreCase = true) }) result += clean
        }
        add(title)
        altTitles.forEach { add(it) }
        add(titleWithoutSuffix(title))
        add(firstWords(title))
        return result.take(max)
    }

    /**
     * Chips shown under the search box. Includes alternative titles, the subtitle-less
     * title, the romanised (alternative) titles and a shortened version.
     */
    fun chips(title: String, altTitles: List<String>, max: Int = 6): List<String> {
        val result = LinkedHashSet<String>()
        fun add(value: String?) {
            val clean = value?.trim()?.takeIf { it.isNotBlank() } ?: return
            if (clean.equals(title.trim(), ignoreCase = true)) return
            if (result.none { it.equals(clean, ignoreCase = true) }) result += clean
        }
        altTitles.forEach { add(it) }
        add(titleWithoutSuffix(title))
        add(firstWords(title, 3))
        add(firstWords(title, 2))
        return result.take(max)
    }
}

/** Match quality shown on manual search results. */
object CoverMatchBadge {
    const val EXACT_THRESHOLD = 0.995
    const val CLOSE_THRESHOLD = 0.8
    const val MANUAL_THRESHOLD = 0.35

    fun label(score: Double): String = when {
        score >= EXACT_THRESHOLD -> "exact"
        score >= CLOSE_THRESHOLD -> "close"
        else -> "weak"
    }

    fun isConfident(score: Double): Boolean = score >= CLOSE_THRESHOLD

    fun isExact(score: Double): Boolean = score >= EXACT_THRESHOLD
}
