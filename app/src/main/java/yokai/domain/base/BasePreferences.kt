package yokai.domain.base

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.preference.Preference
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.core.preference.getEnum
import eu.kanade.tachiyomi.util.system.GLUtil
import yokai.i18n.MR

class BasePreferences(private val preferenceStore: PreferenceStore) {
    fun displayProfile() = preferenceStore.getString("pref_display_profile_key", "")

    fun hasShownOnboarding() = preferenceStore.getBoolean(Preference.appStateKey("onboarding_complete"), false)

    fun longTapBrowseNavBehaviour() = preferenceStore.getEnum("pref_browser_long_tap", LongTapBrowse.DEFAULT)

    enum class LongTapBrowse(val titleResId: StringResource) {
        DEFAULT(MR.strings.browse_long_tap_default),
        SEARCH(MR.strings.browse_long_tap_search),
    }

    fun longTapRecentsNavBehaviour() = preferenceStore.getEnum("pref_recents_long_tap", LongTapRecents.DEFAULT)

    enum class LongTapRecents(val titleResId: StringResource) {
        DEFAULT(MR.strings.recents_long_tap_default),
        LAST_READ(MR.strings.recents_long_tap_last_read),
    }

    fun hardwareBitmapThreshold() = preferenceStore.getInt("pref_hardware_bitmap_threshold", GLUtil.SAFE_TEXTURE_LIMIT)

    fun composeLibrary() = preferenceStore.getBoolean("pref_use_compose_library", false)

    fun appIcon() = preferenceStore.getEnum("pref_app_icon", AppIcons.DEFAULT)

    fun downloadCoversOnMobileData() = preferenceStore.getBoolean("pref_download_covers_mobile", false)

    enum class AppIcons(val displayName: String, val id: String, val icon: Int) {
        DEFAULT("Default", "${BuildConfig.APPLICATION_ID}.MainActivityDefault", R.mipmap.ic_launcher_round),
    }
}
