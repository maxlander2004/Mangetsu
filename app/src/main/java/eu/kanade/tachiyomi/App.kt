package eu.kanade.tachiyomi

import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.webkit.WebView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.multidex.MultiDex
import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.imageLoader
import coil3.PlatformContext
import okio.Path.Companion.toOkioPath
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
// import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.google.firebase.crashlytics.ktx.crashlytics
import com.google.firebase.ktx.Firebase
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.core.preference.Preference
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.library.LibraryCoverSyncJob
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.network.AppVisibility
import eu.kanade.tachiyomi.network.CloudflareVerification
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.bundle.ParserBundleLoader
import eu.kanade.tachiyomi.source.bundle.ParserBundleUpdateWorker
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.library.LibraryPresenter
import eu.kanade.tachiyomi.ui.recents.RecentsPresenter
import eu.kanade.tachiyomi.ui.security.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.source.SourcePresenter
import eu.kanade.tachiyomi.util.manga.MangaCoverMetadata
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.ImageUtil
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notification
import eu.kanade.tachiyomi.util.system.setToDefault
import eu.kanade.tachiyomi.util.system.WebViewUtil
import java.security.Security
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onEach
import org.conscrypt.Conscrypt
import org.koin.core.context.startKoin
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.core.CrashlyticsLogWriter
import yokai.core.RollingUniFileLogWriter
import yokai.core.di.appModule
import yokai.core.di.domainModule
import yokai.core.di.initExpensiveComponents
import yokai.core.di.preferenceModule
import yokai.core.migration.Migrator
import yokai.core.migration.migrations.migrations
import yokai.domain.base.BasePreferences
import yokai.domain.storage.StorageManager
import yokai.i18n.MR
import yokai.util.lang.getString

open class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory {

    val preferences: PreferencesHelper by injectLazy()
    val basePreferences: BasePreferences by injectLazy()
    val networkPreferences: NetworkPreferences by injectLazy()
    private val storageManager: StorageManager by injectLazy()

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()

        // The :error_handler process must never run Koin/WorkManager/parser loading: those
        // can crash during start and hide the crash screen. Do the minimum and return.
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            null
        }
        val isErrorProcess = processName != null && processName.endsWith(":error_handler")
        if (isErrorProcess) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { WebView.setDataDirectorySuffix(processName) }
            }
            return
        }

        // TLS 1.3 support for Android 10 and below
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        // Avoid potential crashes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val process = getProcessName()
            if (packageName != process) WebView.setDataDirectorySuffix(process)
        }

        startKoin {
            modules(preferenceModule(this@App), appModule(this@App), domainModule())
        }
        initExpensiveComponents(this)

        // Hydrate persisted Cloudflare solved User-Agents so cf_clearance survives restarts.
        runCatching { CloudflareVerification.init(this) }

        // None of this is needed for the first frame, so it runs off the main thread and the
        // first screen does not wait for a file read, a signature check or a DexClassLoader.
        runCatching { ParserBundleUpdateWorker.schedule(this) }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // Record how the last process ended, for "Dump crash logs".
            runCatching { eu.kanade.tachiyomi.util.ProcessExitLog.record(this@App) }
            runCatching {
                val f = java.io.File(filesDir, eu.kanade.tachiyomi.ui.crash.GlobalExceptionHandler.LAST_CRASH_FILE)
                if (f.exists()) {
                    co.touchlab.kermit.Logger.e { "Previous launch crashed:\n${f.readText()}" }
                }
            }
            runCatching { Injekt.get<eu.kanade.tachiyomi.data.cache.CoverCache>().deleteCachedCovers() }
            // One-time migration: clear done/gave-up marks for titles whose cover is missing.
            runCatching {
                val prefs = getSharedPreferences("cover_state_migration", Context.MODE_PRIVATE)
                if (!prefs.getBoolean("v1", false)) {
                    val store = eu.kanade.tachiyomi.data.cover.CoverTitleStateStore(this@App)
                    val getLibrary = Injekt.get<yokai.domain.manga.interactor.GetLibraryManga>()
                    val coverFinder = Injekt.get<eu.kanade.tachiyomi.data.cover.CoverFinder>()
                    val list = getLibrary.await()
                    var cleared = 0
                    for (lm in list) {
                        val m = lm.manga
                        if (m.source == eu.kanade.tachiyomi.source.LocalSource.ID) continue
                        if (coverFinder.hasValidCover(m)) continue
                        val id = m.id ?: continue
                        store.reset(id)
                        cleared++
                    }
                    prefs.edit().putBoolean("v1", true).apply()
                    co.touchlab.kermit.Logger.i { "Cover state migration v1: cleared $cleared missing-cover titles" }
                }
            }
            // Load a downloaded parser bundle, if one is verified and newer.
            runCatching { ParserBundleLoader.loadOnStartup(this@App) }
            // Check for a newer source bundle at most once a day, in the background.
            runCatching {
                val stale = System.currentTimeMillis() - ParserBundleLoader.lastCheckTime(this@App) > 24L * 60 * 60 * 1000
                if (stale) {
                    ParserBundleLoader.checkForUpdate(this@App)
                    ParserBundleLoader.markChecked(this@App)
                }
            }
            runCatching {
                val extensionManager = Injekt.get<eu.kanade.tachiyomi.extension.ExtensionManager>()
                extensionManager.refreshInstalledExtensions()
                preferences.extensionUpdatesCount().set(
                    extensionManager.installedExtensionsFlow.value.count { it.hasUpdate },
                )
            }.onFailure {
                // Never let a stale stored count (from a restored backup) survive a failed load.
                runCatching { preferences.extensionUpdatesCount().set(0) }
            }
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        val scope = ProcessLifecycleOwner.get().lifecycleScope

        networkPreferences.verboseLogging().changes()
            .onEach { enabled ->
                // FlexibleAdapter.enableLogs(if (enabled) Level.VERBOSE else Level.SUPPRESS)
                Logger.setToDefault(buildLogWritersToAdd(storageManager.getLogsDirectory(), enabled))
            }
            .launchIn(scope)

        basePreferences.crashReport().changes()
            .onEach {
                try {
                    Firebase.crashlytics.setCrashlyticsCollectionEnabled(it)
                } catch (e: Exception) {
                    // Probably already enabled/disabled
                }
            }
            .launchIn(scope)

        runCatching { setupNotificationChannels() }

        runCatching { MangaCoverMetadata.load() }

        // One-time migration: remove broken stored covers, then rebuild.
                    runCatching { eu.kanade.tachiyomi.data.cover.BrokenCoverMigrationJob.start(this) }
            runCatching { eu.kanade.tachiyomi.data.cover.CoverQualityPassJob.schedule(this) }
        // No launch-time hydrate/fill: covers are handled by restore fill and library refresh.
        preferences.nightMode().changes()
            .onEach { AppCompatDelegate.setDefaultNightMode(it) }
            .launchIn(scope)

        basePreferences.hardwareBitmapThreshold().let { preference ->
            if (!preference.isSet()) preference.set(GLUtil.DEVICE_TEXTURE_LIMIT)
        }
        basePreferences.hardwareBitmapThreshold().changes()
            .onEach { ImageUtil.hardwareBitmapThreshold = it }
            .launchIn(scope)

        // Show notification to disable Incognito Mode when it's enabled
        preferences.incognitoMode().changes()
            .onEach { enabled ->
                val notificationManager = NotificationManagerCompat.from(this)
                if (enabled) {
                    disableIncognitoReceiver.register()
                    val nContext = localeContext
                    val notification = nContext.notification(Notifications.CHANNEL_INCOGNITO_MODE) {
                        val incogText = nContext.getString(MR.strings.incognito_mode)
                        setContentTitle(incogText)
                        setContentText(nContext.getString(MR.strings.turn_off_, incogText))
                        setSmallIcon(R.drawable.ic_mangetsu_notification)
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                    if (ActivityCompat.checkSelfPermission(
                            this,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        return@onEach
                    }
                    notificationManager.notify(Notifications.ID_INCOGNITO_MODE, notification)
                } else {
                    disableIncognitoReceiver.unregister()
                    notificationManager.cancel(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        initializeMigrator()
    }

    private fun initializeMigrator() {
        val preferenceStore = Injekt.get<PreferenceStore>()

        val preference = preferenceStore.getInt(
            Preference.appStateKey("last_version_code"),
            0,
        )
        if (preference.get() < 141) preference.set(0)

        Logger.i { "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE}" }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations,
            onMigrationComplete = {
                Logger.i { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    override fun onStart(owner: LifecycleOwner) {
        AppVisibility.isForeground = true
        // The hidden Cloudflare solver attaches its WebView to this root view, so its
        // JavaScript timers keep running while the app is in the foreground.
        AppVisibility.currentRoot = runCatching {
            (owner as? android.app.Activity)?.window?.decorView
        }.getOrNull()
    }

    override fun onStop(owner: LifecycleOwner) {
        AppVisibility.isForeground = false
        AppVisibility.currentRoot = null
    }

    override fun onPause(owner: LifecycleOwner) {
        if (!AuthenticatorUtil.isAuthenticating && preferences.lockAfter().get() >= 0) {
            SecureActivityDelegate.locked = true
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        MultiDex.install(this)
    }

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            val stackTrace = Looper.getMainLooper().thread.stackTrace
            val isChromiumCall = stackTrace.any { trace ->
                trace.className.lowercase() in setOf("org.chromium.base.buildinfo", "org.chromium.base.apkinfo") &&
                    trace.methodName.lowercase() in setOf("getall", "getpackagename", "<init>")
            }

            if (isChromiumCall) return WebViewUtil.spoofedPackageName(applicationContext)
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LibraryPresenter.onLowMemory()
        RecentsPresenter.onLowMemory()
        SourcePresenter.onLowMemory()
    }

    protected open fun setupNotificationChannels() {
        Notifications.createChannels(this)
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            preferences.incognitoMode().set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(this@App).apply {
            val callFactoryLazy = lazy { Injekt.get<NetworkHelper>().client }
            components {
                // Android 9 (P) and above has native support for these via ImageDecoder
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }

                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory (Tachiyomi's custom decoder for JXL/AVIF)
                add(TachiyomiImageDecoder.Factory())
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy))
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy))
                // Keyer
                add(MangaKeyer())
                add(MangaCoverKeyer())
            }

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context)
                    .build(),
            )

            // Persist source/favicon images to disk so they load instantly and work offline
            // after the first successful fetch instead of re-downloading on every bind.
            diskCache(
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(64L * 1024 * 1024)
                    .build(),
            )

            crossfade(true)
            allowRgb565(this@App.getSystemService<ActivityManager>()!!.isLowRamDevice)
            // allowHardware(true)
            if (networkPreferences.verboseLogging().get()) {
                logger(DebugLogger())
            }

            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(8))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(3))
        }
            .build()
    }
}

fun buildLogWritersToAdd(logPath: UniFile?): List<LogWriter> {
    val networkPreferences: NetworkPreferences = Injekt.get()
    return buildLogWritersToAdd(logPath, networkPreferences.verboseLogging().get())
}

fun buildLogWritersToAdd(
    logPath: UniFile?,
    isVerbose: Boolean,
) = buildList {
    if (!BuildConfig.DEBUG) add(CrashlyticsLogWriter())

    if (logPath != null && !BuildConfig.DEBUG) add(RollingUniFileLogWriter(logPath = logPath, isVerbose = isVerbose))
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
