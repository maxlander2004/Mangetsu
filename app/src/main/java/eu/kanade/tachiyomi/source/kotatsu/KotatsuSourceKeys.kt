package eu.kanade.tachiyomi.source.kotatsu

object KotatsuSourceKeys {
    fun normalise(name: String): String =
        name.trim().uppercase().replace(Regex("\\s+"), "_")
}