package eu.kanade.tachiyomi.ui.source

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuMangaLoaderContext
import eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceFactory
import eu.kanade.tachiyomi.source.kotatsu.KotatsuSourcePreferences
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.controller.BaseComposeController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.presentation.extensions.ExtensionSourceUiModel
import yokai.presentation.extensions.KotatsuExtensionsScreen

class KotatsuExtensionsController(bundle: Bundle? = null) :
    BaseComposeController(bundle) {

    private val sourceManager: SourceManager = Injekt.get()

    private val _sources = MutableStateFlow<List<ExtensionSourceUiModel>>(emptyList())
    private val sourcesFlow: StateFlow<List<ExtensionSourceUiModel>> = _sources

    @Composable
    override fun ScreenContent() {
        val context = androidx.compose.ui.platform.LocalContext.current
        val sources by sourcesFlow.collectAsState()
        LaunchedEffect(Unit) {
            loadSources(context)
        }
        KotatsuExtensionsScreen(
            sourcesFlow = sourcesFlow,
            onToggleSource = { key, enabled ->
                _sources.value = sources.map { if (it.key == key) it.copy(isEnabled = enabled) else it }
                val prefs = KotatsuSourcePreferences(context)
                prefs.toggleSource(key, enabled)
                sourceManager.rebuildKotatsuSources()
            },
            onEnableAll = {
                _sources.value = sources.map { it.copy(isEnabled = true) }
                val prefs = KotatsuSourcePreferences(context)
                prefs.enableAll(sources.map { it.key }.toSet())
                sourceManager.enableAllKotatsuSources()
            },
            onDisableAll = {
                _sources.value = sources.map { it.copy(isEnabled = false) }
                val prefs = KotatsuSourcePreferences(context)
                prefs.disableAll()
                sourceManager.disableAllKotatsuSources()
            },
            onNavigateBack = { router.handleBack() },
        )
    }

    private fun loadSources(context: android.content.Context) {
        runCatching {
            val kotatsuContext = KotatsuMangaLoaderContext(context)
            val all = KotatsuSourceFactory(kotatsuContext).createSources()
            val prefs = KotatsuSourcePreferences(context)
            prefs.initialize(all.map { it.name.trim().uppercase().replace(Regex("\\s+"), "_") }.toSet())
            _sources.value = all.map { source ->
                val base = (source as? HttpSource)?.baseUrl
                val key = source.name.trim().uppercase().replace(Regex("\\s+"), "_")
                ExtensionSourceUiModel(
                    key = key,
                    name = source.name,
                    domain = base?.removePrefix("https://")?.removePrefix("http://")?.trimEnd('/'),
                    faviconUrl = base?.let { "$it/favicon.ico" },
                    isEnabled = prefs.isEnabled(key),
                )
            }
        }
    }
}