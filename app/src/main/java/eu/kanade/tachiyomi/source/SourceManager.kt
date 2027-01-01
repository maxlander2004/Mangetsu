package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuManga
import eu.kanade.tachiyomi.data.backup.restore.kotatsu.KotatsuSourceResolver
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.DelegatedHttpSource
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import yokai.i18n.MR
import yokai.util.lang.getString

class SourceManager(
    private val context: Context,
) {

    private val kotatsuPrefs = eu.kanade.tachiyomi.source.kotatsu.KotatsuSourcePreferences(context)

    private val kotatsuContext by lazy { eu.kanade.tachiyomi.source.kotatsu.KotatsuMangaLoaderContext(context) }
    private val cachedKotatsuSources = java.util.concurrent.atomic.AtomicReference<List<eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource>?>(null)
    private fun allKotatsuSources(): List<eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource> {
        cachedKotatsuSources.get()?.let { return it }
        val created = eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceFactory(kotatsuContext).createSources()
        cachedKotatsuSources.compareAndSet(null, created)
        return cachedKotatsuSources.get() ?: created
    }

    private val scope = CoroutineScope(Job() + Dispatchers.IO)

    private val sourcesMapFlow = MutableStateFlow(ConcurrentHashMap<Long, Source>())

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    private val identityStore = SourceIdentityStore(context)

    /** Completed when the first source map is published, so callers can wait for it. */
    private val ready = CompletableDeferred<Unit>()

    /** Names for restored sources this build does not have, so they do not show a number. */
    private val stubSourceNames = ConcurrentHashMap<Long, String>()

    fun registerStubSourceName(sourceId: Long, name: String) {
        if (name.isNotBlank()) stubSourceNames[sourceId] = name
    }

    val catalogueSources: Flow<List<CatalogueSource>> = sourcesMapFlow.map { it.values.filterIsInstance<CatalogueSource>() }
    val onlineSources: Flow<List<HttpSource>> = catalogueSources.map { it.filterIsInstance<HttpSource>() }

    // FIXME: Delegated source, unused at the moment, J2K only delegate deep links
    private val delegatedSources = emptyList<DelegatedSource>().associateBy { it.sourceId }

    init {
        scope.launch {
            try {
                val extensions = emptyList<eu.kanade.tachiyomi.extension.model.Extension.Installed>()
                val mutableMap = ConcurrentHashMap<Long, Source>(mapOf(LocalSource.ID to LocalSource(context)))
                extensions.forEach { extension ->
                    extension.sources.forEach {
                        mutableMap[it.id] = it
                        //delegatedSources[it.id]?.delegatedHttpSource?.delegate = it as? HttpSource
                        //registerStubSource(it)
                    }
                }
                // Embed Kotatsu parsers as built-in sources. Only enabled sources are
                // kept so the user's enable/disable choice is honoured.
                runCatching {
                    val allSources = allKotatsuSources()
                    // On first launch enable only a small, sensible set: sources matching the
                    // device language plus English, capped to 12. Users can add more later.
                    val deviceLang = java.util.Locale.getDefault().language
                    val initialKeys = allSources
                        .filter { it.lang.equals(deviceLang, ignoreCase = true) || it.lang.equals("en", ignoreCase = true) }
                        .take(12)
                        .map { KotatsuSourceKeys.normalise(it.name) }
                        .toSet()
                    kotatsuPrefs.initialize(initialKeys)
                    allSources
                        .filter { kotatsuPrefs.isEnabled(KotatsuSourceKeys.normalise(it.name)) }
                        .forEach { mutableMap[it.id] = it }
                    // Save the identity of every parser, enabled or not, so a manga can find
                    // its source again after an update changes the source id.
                    allSources.forEach { saveIdentity(it) }
                }
                sourcesMapFlow.value = mutableMap
            } finally {
                ready.complete(Unit)
            }
        }
    }

    /** Suspends until the source list is built, or until [timeoutMs] passes. */
    suspend fun awaitReady(timeoutMs: Long = 20_000L): Boolean =
        withTimeoutOrNull(timeoutMs) { ready.await(); true } ?: false

    private fun saveIdentity(source: Source) {
        val id = source.id
        if (id == LocalSource.ID) return
        val identity = if (source is KotatsuCatalogueSource) {
            SourceIdentity(
                parserName = source.kotatsuSource.name,
                title = source.kotatsuSource.title,
                locale = source.kotatsuSource.locale,
                displayName = source.name,
            )
        } else {
            SourceIdentity(displayName = source.name)
        }
        identityStore.save(id, identity)
    }

    private fun ensureKotatsuSourceLoaded(source: KotatsuCatalogueSource) {
        if (get(source.id) != null) return
        val key = KotatsuSourceKeys.normalise(source.name)
        if (!kotatsuPrefs.isEnabled(key)) {
            kotatsuPrefs.toggleSource(key, true)
        }
        rebuildKotatsuSources()
    }

    /**
     * Finds the source of a saved manga, even when the source is disabled or its id changed.
     * The caller updates the stored manga source when the returned id differs.
     */
    suspend fun resolveMangaSource(manga: Manga): Source? {
        awaitReady()
        get(manga.source)?.let { return it }
        if (manga.source == LocalSource.ID) return null

        val allKotatsu = runCatching { allKotatsuSources() }.getOrDefault(emptyList())

        // 1. The same parser, but disabled. Enable it and use it again.
        allKotatsu.firstOrNull { it.id == manga.source }?.let { source ->
            ensureKotatsuSourceLoaded(source)
            get(source.id)?.let { return it }
        }

        // 2. The saved identity of this id. This covers a source id that changed.
        val stored = identityStore.get(manga.source)
        if (stored != null) {
            val candidates = allKotatsu.map {
                SourceCandidate(
                    id = it.id,
                    parserName = it.kotatsuSource.name,
                    title = it.kotatsuSource.title,
                    locale = it.kotatsuSource.locale,
                    displayName = it.name,
                )
            }
            val match = SourceIdentityMatcher.match(stored, candidates)
            if (match != null) {
                val source = allKotatsu.firstOrNull { it.id == match.id }
                if (source != null) {
                    ensureKotatsuSourceLoaded(source)
                    get(source.id)?.let { return it }
                }
            }
        }

        // 3. A saved name from a backup or from the stub source.
        val stubName = runCatching { getOrStub(manga.source).name }.getOrNull().orEmpty()
        if (stubName.isNotBlank() && stubName != manga.source.toString()) {
            val byName = findSourceByName(stubName)
            if (byName != null) {
                if (byName is KotatsuCatalogueSource) ensureKotatsuSourceLoaded(byName)
                get(byName.id)?.let { return it }
            }
        }

        // 4. Last fallback: match the manga title and url against every parser, enabled or not.
        val candidates = buildList<CatalogueSource> {
            addAll(getCatalogueSources())
            val known = getCatalogueSources().mapTo(HashSet()) { it.id }
            allKotatsu.forEach { if (it.id !in known) add(it) }
        }
        val resolver = KotatsuSourceResolver(candidates)
        val resolved = resolver.resolve(
            KotatsuManga(
                title = manga.title,
                url = manga.url,
                source = stored?.parserName?.takeIf { it.isNotBlank() } ?: stubName,
            ),
        ) ?: return null
        val source = allKotatsu.firstOrNull { it.id == resolved.id }
        if (source != null) {
            ensureKotatsuSourceLoaded(source)
            get(source.id)?.let { return it }
        }
        return get(resolved.id)
    }

//        scope.launch {
//            sourceRepository.subscribeAll()
//                .collectLatest { sources ->
//                    val mutableMap = stubSourcesMap.toMutableMap()
//                    sources.forEach {
//                        mutableMap[it.id] = StubSource(it)
//                    }
//                }
//        }

    fun get(sourceKey: Long): Source? {
        runBlocking { awaitReady(5_000L) }
        sourcesMapFlow.value[sourceKey]?.let { return it }
        if (sourceKey == LocalSource.ID) return null
        // Reload a missing source instead of returning null after the app returns from background.
        runCatching {
            allKotatsuSources().firstOrNull { it.id == sourceKey }?.let { source ->
                ensureKotatsuSourceLoaded(source)
            }
        }
        return sourcesMapFlow.value[sourceKey]
    }

    fun getOrStub(sourceKey: Long): Source {
        return sourcesMapFlow.value[sourceKey] ?: stubSourcesMap.getOrPut(sourceKey) {
            runBlocking { StubSource(sourceKey) }
        }
    }

    fun isDelegatedSource(source: Source): Boolean {
        return delegatedSources.values.count { it.sourceId == source.id } > 0
    }

    fun getDelegatedSource(urlName: String): DelegatedHttpSource? {
        return delegatedSources.values.find { it.urlName == urlName }?.delegatedHttpSource
    }

    fun getOnlineSources() = sourcesMapFlow.value.values.filterIsInstance<HttpSource>()

    fun getCatalogueSources() = sourcesMapFlow.value.values.filterIsInstance<CatalogueSource>()

    /** Every embedded Kotatsu parser, enabled or not, so the Extensions tab can list them all. */
    fun getAllKotatsuSources(): List<eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource> =
        runCatching { allKotatsuSources() }.getOrDefault(emptyList())

    fun isKotatsuSourceEnabled(sourceId: Long): Boolean {
        val source = runCatching { allKotatsuSources().firstOrNull { it.id == sourceId } }.getOrNull()
            ?: return false
        return kotatsuPrefs.isEnabled(eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(source.name))
    }

    fun setKotatsuSourceEnabled(sourceId: Long, enabled: Boolean) {
        // Resolve the source's name from the full (unfiltered) list so toggling works
        // even when the source is currently disabled.
        val name = allKotatsuSources().firstOrNull { it.id == sourceId }?.name
        if (name != null) {
            kotatsuPrefs.toggleSource(eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(name), enabled)
            rebuildKotatsuSources()
        }
    }

    fun enableAllKotatsuSources() {
        runCatching {
            val keys = allKotatsuSources().map { eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(it.name) }.toSet()
            kotatsuPrefs.enableAll(keys)
        }
        rebuildKotatsuSources()
    }

    /** Letters and digits only, so `LAGOONSCANS`, `Lagoon Scans` and `lagoon_scans` compare equal. */
    private fun kotatsuKey(raw: String): String =
        raw.lowercase().removeSuffix("parser").removeSuffix(".kt").filter { it.isLetterOrDigit() }

    /**
     * Finds the embedded Kotatsu parser that a Kotatsu backup entry names. Backups store the
     * Kotatsu source name (`LAGOONSCANS`), which differs from our title (`Lagoon Scans`), so
     * both the Kotatsu name, the title and our own name are compared without separators.
     */
    fun findKotatsuSource(nameOrTitle: String): eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource? {
        val wanted = kotatsuKey(nameOrTitle)
        if (wanted.isEmpty()) return null
        return runCatching {
            val sources = allKotatsuSources()
            fun keysOf(source: eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource): List<String> =
                listOf(
                    kotatsuKey(source.kotatsuSource.name),
                    kotatsuKey(source.kotatsuSource.title),
                    kotatsuKey(source.name),
                )
            sources.firstOrNull { wanted in keysOf(it) }
                ?: sources.firstOrNull { source ->
                    // "MangaKakalot" also finds "MangaKakalot.com".
                    keysOf(source).any { key ->
                        key.length >= 5 && wanted.length >= 5 &&
                            (key.startsWith(wanted) || wanted.startsWith(key))
                    }
                }
        }.getOrNull()
    }

    /**
     * Finds a source by name among the installed extensions and the embedded Kotatsu parsers,
     * enabled or not, so a restored manga can be attached to the same site under a new id.
     */
    fun findSourceByName(name: String): Source? {
        if (name.isBlank()) return null
        return runCatching {
            getCatalogueSources().firstOrNull { it.name.equals(name, ignoreCase = true) }
        }.getOrNull() ?: findKotatsuSource(name)
    }

    /** Enables many Kotatsu parsers and rebuilds the source list once. */
    fun enableKotatsuSources(sourceNames: Collection<String>) {
        val keys = sourceNames
            .mapNotNull { findKotatsuSource(it) }
            .map { eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(it.name) }
            .distinct()
        if (keys.isEmpty()) return
        runCatching { kotatsuPrefs.enableAll(keys.toSet()) }
        rebuildKotatsuSources()
    }

    /**
     * Enables a Kotatsu parser when its (possibly disabled) name matches [sourceName], so a
     * restored manga can keep using its original source instead of being dropped.
     */
    fun ensureKotatsuSourceEnabled(sourceName: String): Boolean {
        if (sourceName.isBlank()) return false
        return runCatching {
            val match = findKotatsuSource(sourceName) ?: return false
            kotatsuPrefs.toggleSource(eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(match.name), true)
            rebuildKotatsuSources()
            true
        }.getOrDefault(false)
    }

    fun disableAllKotatsuSources() {
        kotatsuPrefs.disableAll()
        rebuildKotatsuSources()
    }

    fun rebuildKotatsuSources() {
        // The initial map holds the Local source and the installed extensions. Do not
        // rebuild on a half-initialised map, or those sources would be dropped.
        if (sourcesMapFlow.value.isEmpty()) return
        val mutableMap = ConcurrentHashMap<Long, Source>(sourcesMapFlow.value)
        // Remove existing Kotatsu sources first.
        val kotatsuIds = allKotatsuSources().map { it.id }.toSet()
        kotatsuIds.forEach { mutableMap.remove(it) }
        allKotatsuSources()
            .filter { kotatsuPrefs.isEnabled(eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(it.name)) }
            .forEach { mutableMap[it.id] = it }
        sourcesMapFlow.value = mutableMap
    }


    @Suppress("OverridingDeprecatedMember")
    inner class StubSource(override val id: Long) : Source {

        override val name: String
            get() = stubSourceNames[id] ?: id.toString()

        override val supportsLatest: Boolean
            get() = false

        override suspend fun getPopularManga(page: Int): MangasPage =
            throw getSourceNotInstalledException()

        override suspend fun getLatestUpdates(page: Int): MangasPage =
            throw getSourceNotInstalledException()

        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw getSourceNotInstalledException()

        override suspend fun getMangaDetails(manga: SManga): SManga =
            throw getSourceNotInstalledException()

        override suspend fun getChapterList(manga: SManga): List<SChapter> =
            throw getSourceNotInstalledException()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate =
            throw getSourceNotInstalledException()

        override suspend fun getPageList(chapter: SChapter): List<Page> =
            throw getSourceNotInstalledException()

        override fun toString(): String {
            return name
        }

        private fun getSourceNotInstalledException(): Exception {
            return SourceNotFoundException(
                context.getString(
                    MR.strings.source_not_installed_,
                    stubSourceNames[id] ?: id.toString(),
                ),
                id,
            )
        }

        override fun hashCode(): Int {
            return id.hashCode()
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as StubSource
            return id == other.id
        }
    }

    private data class DelegatedSource(
        val urlName: String,
        val sourceId: Long,
        val delegatedHttpSource: DelegatedHttpSource,
    )
}

class SourceNotFoundException(message: String, val id: Long) : Exception(message)
