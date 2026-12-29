package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.Headers
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.parseAs
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.withIOContext
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.base.models.Version

class AppUpdateChecker(
    private val json: Json = Injekt.get(),
    private val networkService: NetworkHelper = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
) {

    suspend fun checkForUpdate(
        context: Context,
        isUserPrompt: Boolean = false,
        doExtrasAfterNewUpdate: Boolean = true,
        quiet: Boolean = false,
    ): AppUpdateResult {
        // Limit automatic checks to once a day at most, unless forced or quiet foreground checks.
        if (!isUserPrompt && !quiet && Date().time < preferences.lastAppCheck().get() + TimeUnit.DAYS.toMillis(1)) {
            return AppUpdateResult.NoNewUpdate
        }

        return withIOContext {
            val result = if (preferences.checkForBetas().get()) {
                networkService.client
                    .newCall(GET("https://api.github.com/repos/$GITHUB_REPO/releases"))
                    .await()
                    .parseAs<List<GithubRelease>>()
                    .let { githubReleases ->
                        val releases =
                            githubReleases.take(10).filter { isNewVersion(it.version) }
                        // Check if any of the latest versions are newer than the current version
                        val release = releases
                            .maxWithOrNull { r1, r2 ->
                                when {
                                    r1.version == r2.version -> 0
                                    isNewVersion(r2.version, r1.version) -> -1
                                    else -> 1
                                }
                            }
                        preferences.lastAppCheck().set(Date().time)

                        if (release != null) {
                            AppUpdateResult.NewUpdate(release)
                        } else {
                            AppUpdateResult.NoNewUpdate
                        }
                    }
            } else {
                val etag = preferences.lastAppUpdateEtag().get()
                val lastModified = preferences.lastAppUpdateLastModified().get()
                val headersBuilder = Headers.Builder()
                // A manual "Check for updates" must always fetch the latest release; cached
                // ETag/Last-Modified can otherwise make GitHub answer 304 and hide a newer
                // release the user skipped earlier.
                if (!isUserPrompt) {
                    if (etag.isNotBlank()) {
                        headersBuilder.add("If-None-Match", etag)
                    }
                    if (lastModified.isNotBlank()) {
                        headersBuilder.add("If-Modified-Since", lastModified)
                    }
                }
                val request = GET(
                    "https://api.github.com/repos/$GITHUB_REPO/releases/latest",
                    headers = headersBuilder.build(),
                )
                val response = networkService.client.newCall(request).await()
                if (response.code == 304) {
                    preferences.lastAppCheck().set(Date().time)
                    AppUpdateResult.NoNewUpdate
                } else {
                    val release = response.parseAs<GithubRelease>()
                    response.header("ETag")?.let { preferences.lastAppUpdateEtag().set(it) }
                    response.header("Last-Modified")?.let { preferences.lastAppUpdateLastModified().set(it) }
                    preferences.lastAppCheck().set(Date().time)

                    // Check if latest version is newer than the current version
                    if (isNewVersion(release.version)) {
                        AppUpdateResult.NewUpdate(release)
                    } else {
                        AppUpdateResult.NoNewUpdate
                    }
                }
            }
            if (doExtrasAfterNewUpdate && result is AppUpdateResult.NewUpdate) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    preferences.appShouldAutoUpdate().get() != AppDownloadInstallJob.NEVER
                ) {
                    AppDownloadInstallJob.start(context, null, false, waitUntilIdle = true)
                }
                val notifier = AppUpdateNotifier(context.localeContext)
                if (result.release.info.contains("parser update", ignoreCase = true)) {
                    notifier.promptSourceUpdate(result.release)
                } else {
                    notifier.promptUpdate(result.release)
                }
            }

            result
        }
    }

    @VisibleForTesting
    fun isNewVersion(newVersion: String, currentVersion: String = BuildConfig.VERSION_NAME): Boolean =
        try {
            Version.parse(newVersion) > Version.parse(currentVersion)
        } catch (e: IllegalArgumentException) {
            false
        }
}

val RELEASE_TAG: String by lazy {
    if (BuildConfig.NIGHTLY) {
        "r${BuildConfig.COMMIT_COUNT}"
    } else {
        "v${BuildConfig.VERSION_NAME}"
    }
}

val GITHUB_REPO: String by lazy {
    if (BuildConfig.NIGHTLY) {
        "maxlander2004/Mangetsu"
    } else {
        "maxlander2004/Mangetsu"
    }
}

val RELEASE_URL = "https://github.com/$GITHUB_REPO/releases/tag/$RELEASE_TAG"
