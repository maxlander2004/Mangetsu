package eu.kanade.tachiyomi.source

import android.content.Context

/**
 * Saved identity of a source. A manga stores only the source id, and a parser update can change
 * that id. The identity lets the app find the same source again after an app update, or after the
 * source was disabled.
 */
data class SourceIdentity(
    val parserName: String = "",
    val title: String = "",
    val locale: String = "",
    val displayName: String = "",
)

/** A source that is available on this build, with the fields used to match an identity. */
data class SourceCandidate(
    val id: Long,
    val parserName: String = "",
    val title: String = "",
    val locale: String = "",
    val displayName: String = "",
)

/** Pure matching rules, so they can be tested without Android. */
object SourceIdentityMatcher {

    /** Letters and digits only, so `MANGA_READ`, `MangaRead` and `MangaReadParser` compare equal. */
    fun key(raw: String): String = raw
        .lowercase()
        .removeSuffix("parser")
        .removeSuffix(".kt")
        .filter { it.isLetterOrDigit() }

    fun match(stored: SourceIdentity, candidates: List<SourceCandidate>): SourceCandidate? {
        val parserKey = key(stored.parserName)
        if (parserKey.isNotEmpty()) {
            candidates.firstOrNull { key(it.parserName) == parserKey && localeFits(stored, it) }
                ?.let { return it }
            candidates.firstOrNull { key(it.parserName) == parserKey }?.let { return it }
        }

        val titleKey = key(stored.title)
        if (titleKey.isNotEmpty()) {
            candidates.firstOrNull { key(it.title) == titleKey && localeFits(stored, it) }
                ?.let { return it }
            candidates.firstOrNull { key(it.displayName) == titleKey && localeFits(stored, it) }
                ?.let { return it }
        }

        val displayKey = key(stored.displayName)
        if (displayKey.isNotEmpty()) {
            candidates.firstOrNull {
                key(it.displayName) == displayKey ||
                    key(it.title) == displayKey ||
                    key(it.parserName) == displayKey
            }?.let { return it }
        }
        return null
    }

    private fun localeFits(stored: SourceIdentity, candidate: SourceCandidate): Boolean =
        stored.locale.isBlank() ||
            candidate.locale.isBlank() ||
            stored.locale.equals(candidate.locale, ignoreCase = true)
}

/** Persists [SourceIdentity] per source id in a small SharedPreferences file. */
class SourceIdentityStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(id: Long, identity: SourceIdentity) {
        if (identity.parserName.isBlank() &&
            identity.title.isBlank() &&
            identity.displayName.isBlank()
        ) {
            return
        }
        prefs.edit()
            .putString(key(id, "p"), identity.parserName)
            .putString(key(id, "t"), identity.title)
            .putString(key(id, "l"), identity.locale)
            .putString(key(id, "d"), identity.displayName)
            .apply()
    }

    fun get(id: Long): SourceIdentity? {
        val parser = prefs.getString(key(id, "p"), null).orEmpty()
        val title = prefs.getString(key(id, "t"), null).orEmpty()
        val locale = prefs.getString(key(id, "l"), null).orEmpty()
        val display = prefs.getString(key(id, "d"), null).orEmpty()
        if (parser.isBlank() && title.isBlank() && display.isBlank()) return null
        return SourceIdentity(parser, title, locale, display)
    }

    fun all(): Map<Long, SourceIdentity> {
        val ids = prefs.all.keys
            .filter { it.startsWith(PREFIX) && it.endsWith("_p") }
            .mapNotNull { it.removePrefix(PREFIX).removeSuffix("_p").toLongOrNull() }
        return ids.mapNotNull { id -> get(id)?.let { id to it } }.toMap()
    }

    private fun key(id: Long, field: String) = "$PREFIX${id}_$field"

    companion object {
        private const val PREFS_NAME = "mangetsu_source_ids"
        private const val PREFIX = "id_"
    }
}
