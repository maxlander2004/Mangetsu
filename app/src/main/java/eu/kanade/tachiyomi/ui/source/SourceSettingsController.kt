package eu.kanade.tachiyomi.ui.source

import android.os.Bundle
import com.bluelinelabs.conductor.Controller
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.setting.SettingsLegacyController
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.preference.PreferenceScreen

class SourceSettingsController(bundle: Bundle? = null) : SettingsLegacyController() {

    private val sourceId: Long = bundle?.getLong(SOURCE_ID_KEY) ?: 0L
    private val sourceManager: SourceManager = Injekt.get()

    override fun setupPreferenceScreen(screen: PreferenceScreen): PreferenceScreen {
        val source = sourceManager.get(sourceId) as? ConfigurableSource
        source?.setupPreferenceScreen(screen)
        screen.title = source?.name ?: "Source settings"
        return screen
    }

    companion object {
        const val SOURCE_ID_KEY = "source_id"
    }
}
