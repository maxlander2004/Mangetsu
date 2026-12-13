package eu.kanade.tachiyomi.ui.updateerrors

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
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
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.UpdateErrorStore
import eu.kanade.tachiyomi.ui.main.SearchActivity
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.setThemeByPref
import uy.kohesive.injekt.injectLazy
import eu.kanade.tachiyomi.data.preference.PreferencesHelper

class UpdateErrorsActivity : AppCompatActivity() {
    private val preferences: PreferencesHelper by injectLazy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setThemeByPref(preferences)
        setContent {
            UpdateErrorsScreen()
        }
    }
}

@Composable
fun UpdateErrorsScreen() {
    val context = LocalContext.current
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