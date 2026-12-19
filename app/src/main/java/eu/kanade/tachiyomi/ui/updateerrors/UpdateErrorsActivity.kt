package eu.kanade.tachiyomi.ui.updateerrors

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import yokai.presentation.theme.AppComposeScreen
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.cover.CoverFinderReport
import eu.kanade.tachiyomi.data.library.CoverSyncReport
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport
import eu.kanade.tachiyomi.data.library.UpdateErrorStore
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.main.SearchActivity
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.setThemeByPref
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

class UpdateErrorsActivity : AppCompatActivity() {
    private val preferences: PreferencesHelper by injectLazy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setThemeByPref(preferences)
        setContent {
            AppComposeScreen {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Library refresh report") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(modifier = androidx.compose.ui.Modifier.padding(padding)) {
                        UpdateErrorsScreen()
                    }
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Library update report", text))
    Toast.makeText(context, "Report copied", Toast.LENGTH_SHORT).show()
}

@Composable
fun UpdateErrorsScreen() {
    val context = LocalContext.current
    val run = LibraryUpdateReport.loadRun(context)
    val coverSync = CoverSyncReport.load(context)
    val coverFind = CoverFinderReport.load(context)
    if (run != null) {
        LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            if (coverSync != null || coverFind != null) {
                item {
                    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        Text("Cover diagnostics", style = MaterialTheme.typography.titleMedium)
                        coverSync?.let { report ->
                            Text(report.diagnostics(), style = MaterialTheme.typography.bodySmall)
                        }
                        coverFind?.let { report ->
                            Text("Finder: ${report.summary()}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            item {
                Text(run.summary(), style = MaterialTheme.typography.titleMedium)
                if (run.cancelled) {
                    Text("Cancelled before the end.", style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.padding(vertical = 8.dp)) {
                    Button(onClick = { copyToClipboard(context, run.reportText()) }) { Text("Copy report") }
                    Button(onClick = { LibraryUpdateJob.startNow(context) }) { Text("Retry all") }
                }
            }
            if (run.captchaTitles.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(
                            "Needs captcha (${run.captchaTitles.size})",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        run.captchaTitles.forEach { title ->
                            Text("• $title", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            if (run.sourceGroups.isEmpty()) {
                item { Text("No failures.", style = MaterialTheme.typography.bodyMedium) }
            }
            items(run.sourceGroups) { group ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    if (group.collapsed) {
                        Text(
                            "${group.sourceName}: ${group.failed} of ${group.total} failed, ${group.message}",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    } else {
                        Text(
                            "${group.sourceName}: ${group.failed} of ${group.total} failed",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        run.failures.filter { it.sourceId == group.sourceId }.forEach { failure ->
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(
                                    failure.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                failure.message?.let { message ->
                                    Text(
                                        message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * 1.3f,
                                    )
                                }
                            }
                        }
                    }
                    Row {
                        Button(onClick = {
                            LibraryUpdateJob.startNow(context, sourceId = group.sourceId)
                        }) { Text("Retry") }
                        Button(onClick = {
                            val base = runCatching {
                                (Injekt.get<SourceManager>().get(group.sourceId) as? HttpSource)?.baseUrl
                            }.getOrNull()
                            val first = run.failures.firstOrNull { it.sourceId == group.sourceId }
                            val url = base ?: first?.publicUrl ?: first?.mangaUrl
                            if (!url.isNullOrBlank()) {
                                val absolute = if (url.startsWith("http")) url else "https://$url"
                                context.startActivity(
                                    WebViewActivity.newIntent(context, absolute, group.sourceId, group.sourceName),
                                )
                            }
                        }) { Text("Open in WebView") }
                    }
                }
            }
        }
        return
    }

    // Fallback: old error store when no saved run exists.
    val removed = UpdateErrorStore.entries.filter { it.cause == UpdateErrorStore.Cause.REMOVED }
    val source = UpdateErrorStore.entries.filter { it.cause == UpdateErrorStore.Cause.SOURCE }
    val network = UpdateErrorStore.entries.filter { it.cause == UpdateErrorStore.Cause.NETWORK }
    val app = UpdateErrorStore.entries.filter { it.cause == UpdateErrorStore.Cause.APP }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item { Text("Removed from source (${removed.size})", style = MaterialTheme.typography.titleMedium) }
        items(removed) { entry -> ErrorItem(entry, context) }
        item { Text("Source not working (${source.size})", style = MaterialTheme.typography.titleMedium) }
        items(source) { entry -> ErrorItem(entry, context) }
        item { Text("Network / timeout (${network.size})", style = MaterialTheme.typography.titleMedium) }
        items(network) { entry -> ErrorItem(entry, context) }
        item { Text("App error (${app.size})", style = MaterialTheme.typography.titleMedium) }
        items(app) { entry -> ErrorItem(entry, context) }
    }
}

@Composable
fun ErrorItem(entry: UpdateErrorStore.Entry, context: android.content.Context) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(entry.title, style = MaterialTheme.typography.bodyLarge)
        Text(entry.sourceName, style = MaterialTheme.typography.bodySmall)
        entry.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row {
            Button(onClick = {
                entry.mangaId?.let { context.startActivity(SearchActivity.openMangaIntent(context, it, true)) }
            }) { Text("Open") }
            Button(onClick = {
                entry.mangaId?.let { context.startActivity(SearchActivity.openMangaIntent(context, it, true)) }
            }) { Text("Migrate") }
            Button(onClick = {
                // Clear removed state for this manga, then retry all.
                entry.mangaId?.let { id ->
                    val prefs = context.getSharedPreferences("mangetsu_removed_manga", android.content.Context.MODE_PRIVATE)
                    val updated = (prefs.getStringSet("ids", emptySet()) ?: emptySet()).toMutableSet()
                    updated.remove(id.toString())
                    prefs.edit().putStringSet("ids", updated).apply()
                    prefs.edit().remove("dead_count_$id").apply()
                }
                UpdateErrorStore.entries.remove(entry)
                LibraryUpdateJob.startNow(context)
            }) { Text("Retry") }
            Button(onClick = {
                val url = entry.publicUrl ?: entry.mangaUrl?.let { raw ->
                    if (raw.startsWith("http")) raw else eu.kanade.tachiyomi.source.kotatsu.KotatsuPublicUrlStore(context).get(entry.sourceId ?: 0L, raw) ?: raw
                }
                if (url != null) {
                    context.startActivity(WebViewActivity.newIntent(context, url, entry.sourceId, entry.title))
                }
            }) { Text("WebView") }
        }
    }
}
