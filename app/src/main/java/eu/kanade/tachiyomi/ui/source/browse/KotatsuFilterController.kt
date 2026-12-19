package eu.kanade.tachiyomi.ui.source.browse

import android.os.Bundle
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

    init {
        viewScope.launchIO {
            val s = source ?: return@launchIO
            try {
                val opts = s.kotatsuFilterOptions()
                options = opts
                loading = false
            } catch (e: Throwable) {
                error = e.message ?: "Filters are not available"
                loading = false
            }
        }
    }

    @androidx.compose.runtime.Composable
    override fun ScreenContent() {
        yokai.presentation.source.KotatsuFilterScreen(
            controller = this,
            source = source,
        )
    }

    fun applyAndClose() {
        val s = source ?: return
        val opts = options ?: return
        val filterList = stateToFilterList(s, state, opts)
        // Find the BrowseSourceController that opened this sheet.
        val prev = router.backstack.getOrNull(router.backstackSize - 2)?.controller as? BrowseSourceController
        prev?.applyKotatsuFilter(state, filterList)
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
        // Reuse source's conversion by building FilterList from state via a helper.
        return source.kotatsuFilterListFromState(state, opts)
    }

    companion object {
        const val SOURCE_ID_KEY = "sourceId"
    }
}
