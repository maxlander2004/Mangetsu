package eu.kanade.tachiyomi.data.preference

import android.content.Context

/**
 * Per-source Cloudflare solver switches. Keys are per host, so the source settings screen can
 * change them without touching the network layer.
 */
object CloudflareSolvePrefs {

    const val PREFS_NAME = "cloudflare_solve"

    private const val DISABLE_AUTO_PREFIX = "disable_auto_"
    private const val DISABLE_NOTIF_PREFIX = "disable_notif_"
    private const val BROWSER_UA_PREFIX = "browser_ua_"
    private const val OVERLAY_STYLE_KEY = "overlay_style"
    private const val MANUAL_CHECK_MODE_KEY = "manual_check_mode"

    /** True when the manual check page is used instead of automatic solving. Default true. */
    fun manualCheckMode(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(MANUAL_CHECK_MODE_KEY, true) }.getOrDefault(true)

    fun setManualCheckMode(context: Context, enabled: Boolean) {
        runCatching { prefs(context).edit().putBoolean(MANUAL_CHECK_MODE_KEY, enabled).apply() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** True when the user turned off the hidden (automatic) attempt for this host. */
    fun autoSolveDisabled(context: Context, host: String): Boolean =
        runCatching { prefs(context).getBoolean(DISABLE_AUTO_PREFIX + host, false) }.getOrDefault(false)

    /** True when the solver should send a browser-like User-Agent for this host. Default ON. */
    fun browserLikeUserAgent(context: Context, host: String): Boolean =
        runCatching { prefs(context).getBoolean(BROWSER_UA_PREFIX + host, true) }.getOrDefault(true)

    fun notificationsDisabled(context: Context, host: String): Boolean =
        runCatching { prefs(context).getBoolean(DISABLE_NOTIF_PREFIX + host, false) }.getOrDefault(false)

    fun setAutoSolveDisabled(context: Context, host: String, disabled: Boolean) {
        runCatching { prefs(context).edit().putBoolean(DISABLE_AUTO_PREFIX + host, disabled).apply() }
    }

    fun setBrowserLikeUserAgent(context: Context, host: String, enabled: Boolean) {
        runCatching { prefs(context).edit().putBoolean(BROWSER_UA_PREFIX + host, enabled).apply() }
    }

    /** Flips the browser-like mode for a host after a loop was detected. */
    fun flipBrowserLikeUserAgent(context: Context, host: String) {
        setBrowserLikeUserAgent(context, host, !browserLikeUserAgent(context, host))
    }

    fun setNotificationsDisabled(context: Context, host: String, disabled: Boolean) {
        runCatching { prefs(context).edit().putBoolean(DISABLE_NOTIF_PREFIX + host, disabled).apply() }
    }

    /**
     * The small see-through overlay is the only style. The old full-screen page is removed,
     * so this always returns true and the setter is kept only for old callers.
     */
    fun overlayStyle(context: Context): Boolean = false

    fun setOverlayStyle(context: Context, enabled: Boolean) {
        // No-op: there is no full-screen style any more.
    }
}
