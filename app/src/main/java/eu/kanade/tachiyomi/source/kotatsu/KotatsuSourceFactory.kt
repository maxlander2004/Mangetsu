package eu.kanade.tachiyomi.source.kotatsu

import org.koitharu.kotatsu.parsers.MangaLoaderContext

/**
 * Builds one [KotatsuCatalogueSource] per parser exposed by the given context's
 * bundle. The context supplies both the bundle and the [MangaLoaderContext]
 * required to instantiate each parser.
 */
class KotatsuSourceFactory(
    private val context: MangaLoaderContext,
) {

    fun createSources(): List<KotatsuCatalogueSource> {
        return context.parsers.sources.map { source ->
            val parser = context.newParserInstance(source)
            KotatsuCatalogueSource(parser)
        }
    }
}
