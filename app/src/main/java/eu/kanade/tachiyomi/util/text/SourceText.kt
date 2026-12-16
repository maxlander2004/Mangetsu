package eu.kanade.tachiyomi.util.text

/**
 * Cleans text that comes from a source parser. A parser may turn a missing JSON
 * field into the literal strings "null", "undefined", "N/A" or an empty value;
 * those are not useful titles and must not reach the library, browse lists or
 * notifications.
 */
fun String?.cleanSourceText(): String? {
    val trimmed = this?.trim()
    if (trimmed.isNullOrBlank()) return null
    val lower = trimmed.lowercase()
    if (lower == "null" || lower == "undefined" || lower == "n/a") return null
    return trimmed
}