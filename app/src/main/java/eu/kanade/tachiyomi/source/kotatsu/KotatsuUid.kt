package eu.kanade.tachiyomi.source.kotatsu

/**
 * Kotatsu ids for manga and chapters.
 *
 * A Kotatsu id is a hash of the parser name and the source-relative url. The same helper runs on
 * import and export, so a chapter written to a backup keeps the id Kotatsu gives it after a fetch.
 */
object KotatsuUid {

    /** Same value as `LONG_HASH_SEED` in the parser library. */
    private const val SEED = 1125899906842597L

    fun generate(sourceName: String, url: String): Long {
        var hash = SEED
        sourceName.forEach { hash = 31 * hash + it.code }
        url.forEach { hash = 31 * hash + it.code }
        return hash
    }
}
