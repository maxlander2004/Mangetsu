package eu.kanade.tachiyomi.ui.source.browse

import android.os.Bundle
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuFilterState
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.base.controller.BaseComposeController
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.withUIContext
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class KotatsuFilterController(bundle: Bundle) : BaseComposeController(bundle) {
    private val sourceId: Long = bundle.getLong(SOURCE_ID_KEY)
    private val sourceManager: SourceManager = Injekt.get()

    private val source: KotatsuCatalogueSource?
        get() = sourceManager.get(sourceId) as? KotatsuCatalogueSource

    var options: MangaListFilterOptions? by mutableStateOf(null)
    var state: KotatsuFilterState by mutableStateOf(KotatsuFilterState())
    var showMoreGenres: Boolean by mutableStateOf(false)
    var loading: Boolean by mutableStateOf(true)
    var error: String? by mutableStateOf(null)

    private var loadStarted: Boolean = false

    fun load(force: Boolean = false) {
        if (!force && loadStarted) return
        loadStarted = true
        loading = true
        error = null
        if (force) options = null
        viewScope.launchIO {
            val s = source ?: return@launchIO
            try {
                val opts = s.kotatsuFilterOptions()
                withUIContext {
                    options = opts
                    loading = false
                    error = null
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withUIContext {
                    error = e.message ?: "Filters are not available"
                    loading = false
                }
            }
        }
    }

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        load()
    }

    @androidx.compose.runtime.Composable
    override fun ScreenContent() {
        yokai.presentation.source.KotatsuFilterScreen(
            controller = this,
            source = source,
        )
    }

    fun applyAndClose() {
        val s = source ?: run { router.popCurrentController(); return }
        val opts = options
        val filterList = if (opts != null) stateToFilterList(s, state, opts) else null
        // Find the BrowseSourceController that opened this screen.
        val prev = (targetController as? BrowseSourceController)
            ?: (router.backstack.getOrNull(router.backstackSize - 2)?.controller as? BrowseSourceController)
        if (filterList != null) {
            prev?.applyKotatsuFilter(state, filterList)
        }
        router.popCurrentController()
    }

    fun reset() {
        state = KotatsuFilterState()
    }

    private fun stateToFilterList(
        source: KotatsuCatalogueSource,
        state: KotatsuFilterState,
        opts: MangaListFilterOptions,
    ): FilterList {
        return source.kotatsuFilterListFromState(state, opts)
    }

    companion object {
        const val SOURCE_ID_KEY = "sourceId"
    }
}
