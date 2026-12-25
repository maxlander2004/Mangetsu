package eu.kanade.tachiyomi.data.updater

import java.util.concurrent.TimeUnit

/**
 * Pure decision rules for the in-app update check.
 *
 * Keeping these rules in one place makes them easy to unit test without
 * Android or network access.
 */
object AppUpdateCheckPolicy {

    /** How long to wait between two checks while the app is in the foreground. */
    const val CHECK_INTERVAL_MS: Long = 3L * 60L * 1000L

    /**
     * Returns true when a check should run now.
     *
     * A check runs only in the foreground, only while online, and no more often
     * than [CHECK_INTERVAL_MS] after the previous check (or immediately on the
     * first check, when [lastCheckMs] is 0).
     */
    fun shouldCheck(
        isForeground: Boolean,
        isOnline: Boolean,
        lastCheckMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!isForeground || !isOnline) return false
        if (lastCheckMs <= 0L) return true
        return nowMs - lastCheckMs >= CHECK_INTERVAL_MS
    }

    /**
     * Returns true when a 304 response means "no new version".
     *
     * A conditional request that comes back with 304 did not change, so there
     * is nothing to notify about.
     */
    fun isNotModified(httpCode: Int): Boolean = httpCode == 304

    /**
     * Returns true when the user should be notified about [newVersion].
     *
     * A notice is shown at most once per version: never for a version that was
     * already notified or already dismissed, and never while the user is in the
     * reader.
     */
    fun shouldNotify(
        newVersion: String,
        lastNotifiedVersion: String,
        lastDismissedVersion: String,
        inReader: Boolean,
    ): Boolean {
        if (inReader) return false
        if (newVersion.isBlank()) return false
        if (newVersion == lastNotifiedVersion) return false
        if (newVersion == lastDismissedVersion) return false
        return true
    }

    /**
     * Returns true when [candidate] is strictly newer than [current].
     *
     * Thin wrapper so the rule can be tested without Android BuildConfig.
     */
    fun isNewer(candidate: String, current: String, isNewVersion: (String, String) -> Boolean): Boolean =
        isNewVersion(candidate, current)
}
