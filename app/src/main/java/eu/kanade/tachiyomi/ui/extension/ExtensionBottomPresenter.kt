package eu.kanade.tachiyomi.ui.extension

import android.content.pm.PackageInstaller
import eu.davidea.flexibleadapter.items.IFlexible
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.model.InstalledExtensionsOrder
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.ui.migration.BaseMigrationPresenter
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.i18n.MR
import yokai.util.lang.getString

typealias ExtensionTuple =
    Triple<List<Extension.Installed>, List<Extension.Untrusted>, List<Extension.Available>>
typealias ExtensionIntallInfo = Pair<InstallStep, PackageInstaller.SessionInfo?>

/**
 * Presenter of [ExtensionBottomSheet].
 */
class ExtensionBottomPresenter : BaseMigrationPresenter<ExtensionBottomSheet>() {

    private var extensions = emptyList<IFlexible<*>>()

    val downloadManager: DownloadManager = Injekt.get()

    private var currentDownloads = hashMapOf<String, ExtensionIntallInfo>()

    private var firstLoad = true

    override fun onCreate() {
        super.onCreate()

        presenterScope.launch {
            extensions = toItems()
            withContext(Dispatchers.Main) { view?.setExtensions(extensions, false) }
            firstTimeMigration()
        }
    }

    fun refreshExtensions() {
        presenterScope.launch {
            extensions = toItems()
            withContext(Dispatchers.Main) { view?.setExtensions(extensions, false) }
        }
    }

    @Synchronized
    private fun toItems(tuple: ExtensionTuple = Triple(emptyList(), emptyList(), emptyList())): List<IFlexible<*>> {
        val context = view?.context ?: return emptyList()
        val activeLangs = preferences.enabledLanguages().get()
        val showNsfwSources = preferences.showNsfwSources().get()

        val (installed, untrusted, available) = tuple

        val items = mutableListOf<IFlexible<*>>()

        // Built-in Kotatsu sources always come first: every parser is listed with its
        // on/off switch, so the Extensions tab is never an empty screen.
        items += kotatsuSourceItems()

        // Legacy extension APK repos/installed/available lists are removed; only
        // the built-in Kotatsu sources (above) and the Migrate tab remain.
        this.extensions = items
        return items
    }

    /**
     * Builds the row list of all embedded Kotatsu parsers, enabled or not.
     */
    private fun kotatsuSourceItems(): List<IFlexible<*>> {
        val context = view?.context ?: return emptyList()
        val sources = runCatching { sourceManager.getAllKotatsuSources() }.getOrDefault(emptyList())
            .sortedBy { it.name.lowercase() }
        if (sources.isEmpty()) return emptyList()
        val header = ExtensionGroupItem(context.getString(MR.strings.built_in_sources), sources.size)
        return sources.map { source ->
            KotatsuSourceItem(
                sourceId = source.id,
                name = source.name,
                lang = source.lang,
                baseUrl = source.baseUrl,
                enabled = runCatching { sourceManager.isKotatsuSourceEnabled(source.id) }.getOrDefault(true),
                header = header,
            )
        }
    }

    /**
     * Turns a Kotatsu parser on or off and refreshes both the list and the Browse tab.
     */
    fun setKotatsuSourceEnabled(sourceId: Long, enabled: Boolean) {
        runCatching { sourceManager.setKotatsuSourceEnabled(sourceId, enabled) }
        refreshExtensions()
        presenterScope.launch {
            withUIContext { view?.onKotatsuSourceToggled() }
        }
    }

    @Synchronized
    private fun updateInstallStep(
        extension: Extension,
        state: InstallStep?,
        session: PackageInstaller.SessionInfo?,
    ): ExtensionItem? {
        val extensions = extensions.toMutableList()
        val position = extensions.indexOfFirst {
            (it as? ExtensionItem)?.extension?.pkgName == extension.pkgName
        }

        return if (position != -1) {
            val item = (extensions[position] as ExtensionItem).copy(
                installStep = state,
                session = session,
            )
            extensions[position] = item

            this.extensions = extensions
            item
        } else {
            null
        }
    }

}
