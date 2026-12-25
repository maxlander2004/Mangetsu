package eu.kanade.tachiyomi.ui.setting.controllers

import android.content.Intent
import android.content.res.XmlResourceParser
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import yokai.i18n.MR
import yokai.util.lang.getString
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverFinderJob
import eu.kanade.tachiyomi.data.updater.AppDownloadInstallJob
import eu.kanade.tachiyomi.ui.coverfinder.CoverFinderActivity
import eu.kanade.tachiyomi.ui.setting.SettingsLegacyController
import eu.kanade.tachiyomi.ui.setting.ThemePreference
import eu.kanade.tachiyomi.ui.setting.bindTo
import eu.kanade.tachiyomi.ui.setting.defaultValue
import eu.kanade.tachiyomi.ui.setting.infoPreference
import eu.kanade.tachiyomi.ui.setting.intListPreference
import eu.kanade.tachiyomi.ui.setting.listPreference
import eu.kanade.tachiyomi.ui.setting.onChange
import eu.kanade.tachiyomi.ui.setting.onClick
import eu.kanade.tachiyomi.ui.setting.preference
import eu.kanade.tachiyomi.ui.setting.preferenceCategory
import eu.kanade.tachiyomi.ui.setting.summaryMRes as summaryRes
import eu.kanade.tachiyomi.ui.setting.switchPreference
import eu.kanade.tachiyomi.ui.setting.titleMRes as titleRes
import eu.kanade.tachiyomi.util.lang.addBetaTag
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.systemLangContext
import uy.kohesive.injekt.injectLazy
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetLibraryManga
import eu.kanade.tachiyomi.source.LocalSource
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import eu.kanade.tachiyomi.data.preference.PreferenceKeys as Keys

class SettingsGeneralController : SettingsLegacyController() {

    private val isUpdaterEnabled = BuildConfig.INCLUDE_UPDATER
    private val getLibraryManga: GetLibraryManga by injectLazy()
    private val coverFinder: CoverFinder by injectLazy()

    var lastThemeXLight: Int? = null

    companion object {
        @Volatile
        private var cachedLanguages: List<Language>? = null
    }
    var lastThemeXDark: Int? = null
    var themePreference: ThemePreference? = null

    override fun setupPreferenceScreen(screen: PreferenceScreen) = screen.apply {
        titleRes = MR.strings.general

        intListPreference(activity) {
            key = Keys.startingTab
            titleRes = MR.strings.starting_screen
            summaryRes = when (preferences.startingTab().get()) {
                -1 -> MR.strings.library
                -2 -> MR.strings.recents
                -3 -> MR.strings.browse
                else -> MR.strings.last_used_library_recents
            }
            entriesRes = arrayOf(
                MR.strings.last_used_library_recents,
                MR.strings.library,
                MR.strings.recents,
                MR.strings.browse,
            )
            entryValues = (0 downTo -3).toList()
            defaultValue = 0
            customSelectedValue = when (val value = preferences.startingTab().get()) {
                in -3..-1 -> value
                else -> 0
            }

            onChange { newValue ->
                summaryRes = when (newValue) {
                    0, 1 -> MR.strings.last_used_library_recents
                    -1 -> MR.strings.library
                    -2 -> MR.strings.recents
                    -3 -> MR.strings.browse
                    else -> MR.strings.last_used_library_recents
                }
                customSelectedValue = when (newValue) {
                    in -3..-1 -> newValue as Int
                    else -> 0
                }
                true
            }
        }

        switchPreference {
            key = Keys.backToStart
            titleRes = MR.strings.back_to_start
            summaryRes = MR.strings.pressing_back_to_start
            defaultValue = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            preference {
                key = "pref_manage_notifications"
                titleRes = MR.strings.pref_manage_notifications
                onClick {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    startActivity(intent)
                }
            }
        }

        preferenceCategory {
            titleRes = MR.strings.app_shortcuts

            switchPreference {
                key = Keys.showSeriesInShortcuts
                titleRes = MR.strings.show_recent_series
                summaryRes = MR.strings.includes_recently_read_updated_added
                defaultValue = true
            }

            switchPreference {
                key = Keys.showSourcesInShortcuts
                titleRes = MR.strings.show_recent_sources
                defaultValue = true
            }

            switchPreference {
                key = Keys.openChapterInShortcuts
                titleRes = MR.strings.series_opens_new_chapters
                summaryRes = MR.strings.no_new_chapters_open_details
                defaultValue = true
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isUpdaterEnabled) {
            preferenceCategory {
                titleRes = MR.strings.auto_updates

                intListPreference(activity) {
                    key = Keys.shouldAutoUpdate
                    titleRes = MR.strings.auto_update_app
                    entryRange = 0..2
                    entriesRes = arrayOf(MR.strings.over_any_network, MR.strings.over_wifi_only, MR.strings.dont_auto_update)
                    defaultValue = AppDownloadInstallJob.ONLY_ON_UNMETERED
                }
            }
        }

        preferenceCategory {
            titleRes = MR.strings.locale
            listPreference(activity) {
                key = Keys.dateFormat
                titleRes = MR.strings.date_format
                entryValues = listOf("", "MM/dd/yy", "dd/MM/yy", "yyyy-MM-dd")
                entries = entryValues.map { value ->
                    if (value == "") {
                        context.getString(MR.strings.system_default)
                    } else {
                        value
                    }
                }
                defaultValue = ""
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                listPreference(activity) {
                    bindTo(preferences.appLanguage())
                    isPersistent = false
                    title = context.getString(MR.strings.language).let {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            it.addBetaTag(context)
                        } else {
                            it
                        }
                    }
                    dialogTitleRes = MR.strings.language

                    val langs = cachedLanguages ?: run {
                        val parsed = mutableListOf<Language>()
                        val parser = context.resources.getXml(R.xml.locales_config)
                        var eventType = parser.eventType
                        while (eventType != XmlResourceParser.END_DOCUMENT) {
                            if (eventType == XmlResourceParser.START_TAG && parser.name == "locale") {
                                for (i in 0..<parser.attributeCount) {
                                    if (parser.getAttributeName(i) == "name") {
                                        val langTag = parser.getAttributeValue(i)
                                        val displayName = LocaleHelper.getLocalizedDisplayName(langTag)
                                        if (displayName.isNotEmpty()) {
                                            parsed.add(Language(langTag, displayName, LocaleHelper.getDisplayName(langTag)))
                                        }
                                    }
                                }
                            }
                            eventType = parser.next()
                        }
                        parsed.sortBy { it.localizedDisplayName }
                        parsed.add(0, Language("", context.systemLangContext.getString(MR.strings.system_default), null))
                        cachedLanguages = parsed
                        parsed
                    }

                    entries = langs.map { it.localizedDisplayName }
                    entryValues = langs.map { it.tag }
                    defaultValue = ""

                    val locale = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
                    if (locale != null) {
                        langs.find { it.tag == locale }?.let { tempValue = langs.indexOf(it) }
                    }

                    onChange {
                        val value = it as String
                        val appLocale: LocaleListCompat = if (value.isBlank()) {
                            preferences.appLanguage().delete()
                            LocaleListCompat.getEmptyLocaleList()
                        } else {
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                preferences.appLanguage().set(value)
                            }
                            LocaleListCompat.forLanguageTags(value)
                        }
                        AppCompatDelegate.setApplicationLocales(appLocale)
                        true
                    }
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    infoPreference(MR.strings.language_requires_app_restart)
                }
            }
        }

        preferenceCategory {
            title = "Updates"
            switchPreference {
                bindTo(preferences.autoCheckAppUpdates())
                title = "Check for app updates automatically"
                summary = "Checks GitHub for a new release while the app is open"
                defaultValue = true
            }
        }

        preferenceCategory {
            title = "Data"
            preference {
                key = "data_used"
                isPersistent = false
                title = "Data used by Mangetsu"
                summary = dataUsedSummary()
                onClick {
                    summary = dataUsedSummary()
                }
            }
        }

        // Compute the missing-cover count in the background so opening General is instant.
        var missingCoverCount = 0
        preferenceCategory {
            title = "Covers"
            val recoverPref = preference {
                key = "recover_missing_covers"
                isPersistent = false
                title = "Recover missing covers"
                summary = "Checking covers…"
                isEnabled = false
                onClick {
                    // Open the screen; it shows the live count and the run controls.
                    startActivity(android.content.Intent(context, CoverFinderActivity::class.java))
                }
            }
            viewScope.launch(Dispatchers.IO) {
                val count = getLibraryManga.await().count { item ->
                    val m = item.manga
                    m.source != LocalSource.ID && !coverFinder.hasCustomCover(m) && !coverFinder.hasValidCover(m)
                }
                missingCoverCount = count
                viewScope.launch(Dispatchers.Main) {
                    recoverPref.summary = if (count == 0) "All titles have a cover" else "$count titles have no cover"
                    recoverPref.isEnabled = count > 0
                }
            }
            switchPreference {
                key = "cover_express_enabled_toggle"
                isPersistent = false
                title = "Cover Express (fill blank covers during refresh)"
                summary = "Tries to fill every blank cover during a library refresh"
                setChecked(context.getSharedPreferences("cover_express", android.content.Context.MODE_PRIVATE).getBoolean("enabled", true))
                onChange { newValue ->
                    context.getSharedPreferences("cover_express", android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean("enabled", newValue as Boolean).apply()
                    true
                }
            }
            preference {
                key = "cover_report"
                isPersistent = false
                title = "Cover report"
                summary = "Show the last cover-fill report"
                onClick {
                    viewScope.launch(Dispatchers.IO) {
                        val report = eu.kanade.tachiyomi.util.CrashLogUtil(context).readCoverReport()
                        viewScope.launch(Dispatchers.Main) {
                            android.app.AlertDialog.Builder(context)
                                .setTitle("Cover report")
                                .setMessage(report)
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                    }
                }
            }
        }

        preferenceCategory {
            titleRes = MR.strings.navigation

            listPreference(activity) {
                bindTo(basePreferences.longTapRecentsNavBehaviour())
                titleRes = MR.strings.recents_long_tap

                val values = BasePreferences.LongTapRecents.entries.toList()
                entriesRes = values.map { it.titleResId }.toTypedArray()
                entryValues = values.map { it.name }.toTypedArray().toList()
            }

            listPreference(activity) {
                bindTo(basePreferences.longTapBrowseNavBehaviour())
                titleRes = MR.strings.browse_long_tap

                val values = BasePreferences.LongTapBrowse.entries.toList()
                entriesRes = values.map { it.titleResId }.toTypedArray()
                entryValues = values.map { it.name }.toTypedArray().toList()
            }
        }
    }

    private fun dataUsedSummary(): String {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        val total = if (rx < 0 || tx < 0) 0L else rx + tx
        return android.text.format.Formatter.formatFileSize(activity!!, total)
    }

    override fun onDestroyView(view: View) {
        super.onDestroyView(view)
        themePreference = null
    }

    override fun onSaveViewState(view: View, outState: Bundle) {
        outState.putInt(::lastThemeXLight.name, themePreference?.lastScrollPostionLight ?: 0)
        outState.putInt(::lastThemeXDark.name, themePreference?.lastScrollPostionDark ?: 0)
        super.onSaveInstanceState(outState)
    }

    override fun onRestoreViewState(view: View, savedViewState: Bundle) {
        super.onRestoreViewState(view, savedViewState)
        lastThemeXLight = savedViewState.getInt(::lastThemeXLight.name)
        lastThemeXDark = savedViewState.getInt(::lastThemeXDark.name)
        themePreference?.lastScrollPostionLight = lastThemeXLight
        themePreference?.lastScrollPostionDark = lastThemeXDark
    }

    data class Language(
        val tag: String,
        val localizedDisplayName: String,
        val displayName: String?,
    )
}
