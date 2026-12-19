package eu.kanade.tachiyomi.ui.coverfinder

import android.content.Context
import android.content.Intent
import android.os.Bundle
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.cover.CoverFinderJob
import eu.kanade.tachiyomi.data.cover.CoverFinderReport
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import yokai.domain.base.BasePreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.util.system.setThemeByPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.injectLazy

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
                    Box(modifier = androidx.compose.ui.Modifier.padding(padding)) {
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

@Composable
fun CoverFinderScreen() {
    val context = LocalContext.current
    var report by remember { mutableStateOf(CoverFinderReport.load(context)) }
    var running by remember { mutableStateOf(CoverFinderJob.isRunning(context)) }
    var showConfirm by remember { mutableStateOf(false) }
    val basePrefs = remember { Injekt.get<BasePreferences>() }
    var mobileData by remember { mutableStateOf(basePrefs.downloadCoversOnMobileData().get()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val (loaded, isRunning) = withContext(Dispatchers.IO) {
                CoverFinderReport.load(context) to CoverFinderJob.isRunning(context)
            }
            report = loaded
            running = isRunning
            delay(400)
        }
    }
    val current = report
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("Find missing covers", style = MaterialTheme.typography.titleLarge)
            if (current != null && running) {
                Text("${current.done} / ${current.total}", style = MaterialTheme.typography.titleMedium)
                if (current.total > 0) {
                    LinearProgressIndicator(
                        progress = { current.done.toFloat() / current.total.toFloat() },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    )
                }
            } else if (current != null) {
                Text(current.summary(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
            } else {
                Text("No cover search has run yet.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            }
            if (showConfirm) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showConfirm = false },
                    title = { Text("Recover missing covers") },
                    text = { Text("Search every library title for a missing cover. This may use network data.") },
                    confirmButton = {
                        Button(onClick = {
                            showConfirm = false
                            CoverFinderJob.startAll(context, force = true)
                            running = true
                        }) { Text("Start") }
                    },
                    dismissButton = {
                        Button(onClick = { showConfirm = false }) { Text("Cancel") }
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showConfirm = true }, enabled = !running) { Text("Start") }
                Button(onClick = {
                    CoverFinderJob.stop(context)
                    running = false
                }, enabled = running) { Text("Stop") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text("Use mobile data")
                androidx.compose.material3.Switch(
                    checked = mobileData,
                    onCheckedChange = {
                        mobileData = it
                        basePrefs.downloadCoversOnMobileData().set(it)
                    },
                )
            }
        }
        if (current != null && !running) {
            if (current.notFound.isEmpty()) {
                item { Text("No titles are without a cover.", modifier = Modifier.padding(top = 12.dp)) }
            } else {
                item {
                    Text(
                        "Still without a cover (${current.notFound.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                    )
                }
                items(current.notFound) { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(item.title, modifier = Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                CoverFinderJob.startSingle(context, item.mangaId)
                            }) { Text("Retry") }
                            Button(onClick = {
                                context.startActivity(CoverPickerActivity.newIntent(context, item.mangaId))
                            }) { Text("Pick cover") }
                        }
                    }
                }
            }
        }
    }
}
