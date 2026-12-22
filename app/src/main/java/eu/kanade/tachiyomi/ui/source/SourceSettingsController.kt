package eu.kanade.tachiyomi.ui.source

import android.os.Bundle
import com.bluelinelabs.conductor.Controller
import eu.kanade.tachiyomi.data.preference.CloudflareSolvePrefs
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.setting.SettingsLegacyController
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import yokai.i18n.MR
import yokai.util.lang.getString

class SourceSettingsController(bundle: Bundle? = null) : SettingsLegacyController() {

    private val sourceId: Long = bundle?.getLong(SOURCE_ID_KEY) ?: 0L
    private val sourceManager: SourceManager = Injekt.get()

    override fun setupPreferenceScreen(screen: PreferenceScreen): PreferenceScreen {
        val source = sourceManager.get(sourceId) as? ConfigurableSource
        source?.setupPreferenceScreen(screen)
        screen.title = source?.name ?: "Source settings"
        addCloudflarePreferences(screen)
        return screen
    }

    /**
     * Per-source switches for the Cloudflare solver. They are stored per host, so the
     * network layer reads them without knowing about sources.
     */
    private fun addCloudflarePreferences(screen: PreferenceScreen) {
        val baseUrl = when (val source = sourceManager.get(sourceId)) {
            is eu.kanade.tachiyomi.source.online.HttpSource -> source.baseUrl
            is eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource -> source.baseUrl
            else -> return
        }
        val host = runCatching { java.net.URL(baseUrl).host }.getOrNull() ?: return
        val context = screen.context

        val disableAuto = SwitchPreferenceCompat(context).apply {
            title = context.getString(MR.strings.disable_auto_captcha_solving)
            summary = context.getString(MR.strings.disable_auto_captcha_solving_summary)
            isChecked = CloudflareSolvePrefs.autoSolveDisabled(context, host)
            setOnPreferenceChangeListener { _, newValue ->
                CloudflareSolvePrefs.setAutoSolveDisabled(context, host, newValue as? Boolean ?: false)
                true
            }
        }
        screen.addPreference(disableAuto)

        val disableNotif = SwitchPreferenceCompat(context).apply {
            title = "Disable captcha notifications"
            summary = "You will not receive notifications about solving CAPTCHA for this source."
            isChecked = CloudflareSolvePrefs.notificationsDisabled(context, host)
            setOnPreferenceChangeListener { _, newValue ->
                CloudflareSolvePrefs.setNotificationsDisabled(context, host, newValue as? Boolean ?: false)
                true
            }
        }
        screen.addPreference(disableNotif)

        val browserUa = SwitchPreferenceCompat(context).apply {
            title = context.getString(MR.strings.captcha_browser_like_user_agent)
            summary = context.getString(MR.strings.captcha_browser_like_user_agent_summary)
            isChecked = CloudflareSolvePrefs.browserLikeUserAgent(context, host)
            setOnPreferenceChangeListener { _, newValue ->
                CloudflareSolvePrefs.setBrowserLikeUserAgent(context, host, newValue as? Boolean ?: true)
                true
            }
        }
        screen.addPreference(browserUa)

        // Global switch. It is shown here because this is where the user looks for captcha
        // settings, but the value is shared by every source.
        val overlayStyle = SwitchPreferenceCompat(context).apply {
            title = "Show the verification box as an overlay"
            summary = "The app stays visible behind a dimmed screen. Turn off for the old full-screen page."
            isChecked = CloudflareSolvePrefs.overlayStyle(context)
            setOnPreferenceChangeListener { _, newValue ->
                CloudflareSolvePrefs.setOverlayStyle(context, newValue as? Boolean ?: true)
                true
            }
        }
        screen.addPreference(overlayStyle)
    }

    companion object {
        const val SOURCE_ID_KEY = "source_id"
    }
}
