package eu.kanade.tachiyomi.ui.coverfinder

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.NetworkType
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverFinderJob
import eu.kanade.tachiyomi.data.cover.CoverFinderProgressStore
import eu.kanade.tachiyomi.data.cover.CoverProposalStore
import eu.kanade.tachiyomi.data.cover.CoverRunProgress
import eu.kanade.tachiyomi.data.cover.CoverRunState
import eu.kanade.tachiyomi.data.cover.CoverWriteRules
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.util.system.setThemeByPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.base.BasePreferences
import yokai.domain.manga.interactor.GetLibraryManga
import yokai.domain.manga.interactor.GetManga
import yokai.presentation.theme.AppComposeScreen

class CoverFinderActivity : AppCompatActivity() {
    private val preferences: PreferencesHelper by injectLazy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setThemeByPref(preferences)
        setContent {
            AppComposeScreen {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Find missing covers") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        CoverFinderScreen()
                    }
                }
            }
        }
    }

    companion object {
        fun newIntent(context: Context) = Intent(context, CoverFinderActivity::class.java)
    }
}

/** One row of the "Still without a cover" list. */
private data class MissingCoverRow(
    val id: Long,
    val title: String,
    val checked: Boolean,
)

@Composable
fun CoverFinderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val finder: CoverFinder = remember { Injekt.get() }
    val getLibraryManga: GetLibraryManga = remember { Injekt.get() }
    val getManga: GetManga = remember { Injekt.get() }
    val basePrefs = remember { Injekt.get<BasePreferences>() }

    var progress by remember { mutableStateOf(CoverFinderProgressStore.load(context)) }
    var missing by remember { mutableStateOf<List<MissingCoverRow>>(emptyList()) }
    var work by remember { mutableStateOf<WorkInfo?>(null) }
    var bulkWork by remember { mutableStateOf<WorkInfo?>(null) }
    var proposalCount by remember { mutableStateOf(CoverProposalStore.load(context).proposals.size) }
    var mobileData by remember { mutableStateOf(basePrefs.downloadCoversOnMobileData().get()) }
    var retryText by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }

    suspend fun refreshMissing() {
        val checked = withContext(Dispatchers.IO) { CoverFinderProgressStore.load(context).checkedIds }
        missing = withContext(Dispatchers.IO) { missingCovers(finder, getLibraryManga, checked) }
        progress = withContext(Dispatchers.IO) { CoverFinderProgressStore.load(context) }
        proposalCount = withContext(Dispatchers.IO) { CoverProposalStore.load(context).proposals.size }
        loading = false
    }

    LaunchedEffect(Unit) {
        refreshMissing()
        while (true) {
            withContext(Dispatchers.IO) {
                progress = CoverFinderProgressStore.load(context)
                work = CoverFinderJob.uniqueWorkInfo(context, CoverFinderJob.TAG_ALL)
                bulkWork = CoverFinderJob.uniqueWorkInfo(context, CoverFinderJob.TAG_BULK)
                proposalCount = CoverProposalStore.load(context).proposals.size
            }
            delay(1_000)
        }
    }
    LaunchedEffect(Unit) {
        // Refresh the list when a cover is saved anywhere in the app.
        LibraryUpdateJob.updateMutableFlow.collect {
            delay(300)
            refreshMissing()
        }
    }

    val running = work?.state == WorkInfo.State.RUNNING || work?.state == WorkInfo.State.ENQUEUED
    val bulkRunning = bulkWork?.state == WorkInfo.State.RUNNING || bulkWork?.state == WorkInfo.State.ENQUEUED

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("Find missing covers", style = MaterialTheme.typography.titleLarge)
            Text(
                statusText(work, progress, missing.size, mobileData),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (work?.state == WorkInfo.State.RUNNING && progress.total > 0) {
                LinearProgressIndicator(
                    progress = { (progress.checked.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    CoverFinderJob.startAll(context, force = true)
                    toast("Started")
                }) { Text("Start") }
                // Resume stays available after a process restart too, when work remains.
                val canResumeRun = !running && progress.checkedIds.isNotEmpty() &&
                    (progress.total == 0 || progress.checked < progress.total)
                if (canResumeRun) {
                    Button(onClick = {
                        CoverFinderJob.startAll(context, force = true, resume = true)
                        toast("Resumed")
                    }) { Text("Resume") }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Button(
                    onClick = {
                        CoverFinderJob.stop(context)
                        toast("Stopped")
                    },
                    enabled = running,
                ) { Text("Stop") }
                if (missing.isNotEmpty()) {
                    Button(
                        onClick = {
                            CoverFinderJob.startBulk(context)
                            toast("Searching other sources")
                        },
                        enabled = !bulkRunning,
                    ) { Text("Search other sources for all (${missing.size})") }
                }
            }
            if (bulkRunning) {
                Text("Searching other sources for all titles…", modifier = Modifier.padding(top = 8.dp))
                Button(
                    onClick = {
                        CoverFinderJob.stopBulk(context)
                        toast("Stopped")
                    },
                    modifier = Modifier.padding(top = 4.dp),
                ) { Text("Stop other-sources search") }
            }
            if (proposalCount > 0) {
                Button(
                    onClick = { context.startActivity(CoverReviewActivity.newIntent(context)) },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Review matches ($proposalCount)") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Use mobile data")
                Switch(
                    checked = mobileData,
                    onCheckedChange = {
                        mobileData = it
                        basePrefs.downloadCoversOnMobileData().set(it)
                    },
                )
            }
        }
        if (loading) {
            item { CircularProgressIndicator(modifier = Modifier.padding(top = 16.dp)) }
        } else if (missing.isEmpty()) {
            item { Text("No titles are without a cover.", modifier = Modifier.padding(top = 16.dp)) }
        } else {
            item {
                Text(
                    "Still without a cover (${missing.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                )
            }
            items(missing, key = { it.id }) { row ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(row.title, style = MaterialTheme.typography.bodyLarge)
                    if (!row.checked) {
                        Text(
                            "Not checked yet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    retryText[row.id]?.let { text ->
                        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Button(
                            onClick = {
                                retryText = retryText + (row.id to "Searching…")
                                scope.launch(Dispatchers.IO) {
                                    val target = runCatching { getManga.awaitById(row.id) }.getOrNull()
                                    val result = target?.let { runCatching { finder.find(it) }.getOrNull() }
                                    val text = when (result?.outcome) {
                                        is CoverFinder.Outcome.Found ->
                                            "Found on ${CoverWriteRules.originLabel(result.outcome.candidate.origin)}"
                                        is CoverFinder.Outcome.NotFound ->
                                            "Not found. Searched ${finder.otherSourceCount()} sources and 4 databases. Try Pick cover."
                                        is CoverFinder.Outcome.TimedOut ->
                                            "Timed out. Try again later."
                                        is CoverFinder.Outcome.Skipped -> "Cover already valid"
                                        null -> "Search failed. Try Pick cover."
                                    }
                                    retryText = retryText + (row.id to text)
                                    refreshMissing()
                                }
                            },
                            enabled = retryText[row.id] != "Searching…",
                        ) {
                            if (retryText[row.id] == "Searching…") {
                                CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp)
                            } else {
                                Text("Retry")
                            }
                        }
                        Button(onClick = {
                            context.startActivity(CoverPickerActivity.newIntent(context, row.id))
                        }) { Text("Pick cover") }
                    }
                }
            }
        }
    }
}

private suspend fun missingCovers(
    finder: CoverFinder,
    getLibraryManga: GetLibraryManga,
    checked: Set<Long>,
): List<MissingCoverRow> {
    val library = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
    return library.mapNotNull { item ->
        val manga = item.manga
        val id = manga.id ?: return@mapNotNull null
        if (manga.source == LocalSource.ID) return@mapNotNull null
        if (finder.hasCustomCover(manga) || finder.hasValidCover(manga)) return@mapNotNull null
        MissingCoverRow(id, manga.title, checked = id in checked)
    }
}

private fun statusText(
    work: WorkInfo?,
    progress: CoverRunProgress,
    missing: Int,
    mobileData: Boolean,
): String {
    return when (work?.state) {
        WorkInfo.State.RUNNING -> "Running ${progress.checked}/${progress.total}. Still missing: $missing."
        WorkInfo.State.ENQUEUED -> {
            val needsWifi = work.constraints.requiredNetworkType == NetworkType.UNMETERED && !mobileData
            when {
                needsWifi -> "Waiting for Wi-Fi (turn on Use mobile data to run now)"
                work.constraints.requiresBatteryNotLow() -> "Waiting for battery"
                else -> "Waiting to start"
            }
        }
        WorkInfo.State.BLOCKED -> "Waiting for the previous job to finish"
        WorkInfo.State.CANCELLED ->
            if (progress.state == CoverRunState.STOPPED) progress.summary(missing) else "Stopped."
        WorkInfo.State.FAILED -> "The search failed. Tap Start to try again."
        WorkInfo.State.SUCCEEDED -> progress.summary(missing)
        null ->
            if (progress.state == CoverRunState.IDLE) "No cover search has run yet."
            else progress.summary(missing)
    }
}
