package eu.kanade.tachiyomi.ui.setting.controllers.debug

import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.setting.SettingsLegacyController
import eu.kanade.tachiyomi.ui.setting.onClick
import eu.kanade.tachiyomi.ui.setting.preference
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withUIContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Debug-only check: calls getPopularManga(1) on up to 5 enabled sources. */
class SourceSelfTestController : SettingsLegacyController() {

    override fun getTitle() = "Source self-test"

    override fun setupPreferenceScreen(screen: PreferenceScreen) = screen.apply {
        if (!BuildConfig.DEBUG) {
            preference {
                title = "Source self-test is debug-only"
                summary = "Build a debug build to run it."
            }
            return@apply
        }
        preference {
            title = "Run source self-test"
            summary = "Calls Popular on up to 5 enabled sources and shows pass or fail."
            onClick { runSelfTest() }
        }
    }

    private fun runSelfTest() {
        val act = activity as? androidx.appcompat.app.AppCompatActivity ?: return
        act.toast("Running source self-test...")
        act.lifecycleScope.launchIO {
            val results = runCatching {
                val manager = Injekt.get<SourceManager>()
                val sources = manager.getCatalogueSources()
                    .filter { eu.kanade.tachiyomi.source.kotatsu.KotatsuSourceKeys.normalise(it.name).let { key -> manager.isKotatsuSourceEnabled(it.id) } }
                    .take(5)
                sources.map { source ->
                    val result = runCatching { source.getPopularManga(1) }
                    result.fold(
                        onSuccess = { page -> "${source.name}: PASS (${page.mangas.size} items)" },
                        onFailure = { e -> "${source.name}: FAIL (${e::class.simpleName}: ${e.message.orEmpty().take(120)})" },
                    )
                }
            }.getOrElse { listOf("Self-test failed: ${it::class.simpleName}: ${it.message.orEmpty().take(120)}") }

            withUIContext {
                val text = results.joinToString("\n")
                android.app.AlertDialog.Builder(act)
                    .setTitle("Source self-test")
                    .setMessage(text)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }
}
