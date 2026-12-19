package eu.kanade.tachiyomi.ui.coverfinder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.cover.CoverCandidate
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverOrigins
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.domain.manga.models.Manga
import yokai.domain.manga.models.MangaUpdate
import eu.kanade.tachiyomi.util.system.setThemeByPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.manga.interactor.GetManga
import yokai.domain.manga.interactor.UpdateManga

class CoverPickerActivity : AppCompatActivity() {
    private val preferences: PreferencesHelper by injectLazy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setThemeByPref(preferences)
        val mangaId = intent.getLongExtra(EXTRA_MANGA_ID, 0L)
        setContent {
            AppComposeScreen {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Find another cover") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(modifier = androidx.compose.ui.Modifier.padding(padding)) {
                        CoverPickerScreen(mangaId)
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_MANGA_ID = "manga_id"
        fun newIntent(context: Context, mangaId: Long) =
            Intent(context, CoverPickerActivity::class.java).putExtra(EXTRA_MANGA_ID, mangaId)
    }
}

@Composable
fun CoverPickerScreen(mangaId: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val finder: CoverFinder = remember { Injekt.get() }
    val getManga: GetManga = remember { Injekt.get() }
    val updateManga: UpdateManga = remember { Injekt.get() }
    val coverCache: CoverCache = remember { Injekt.get() }
    var manga by remember { mutableStateOf<Manga?>(null) }
    var candidates by remember { mutableStateOf<List<CoverCandidate>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val target = manga ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openInputStream(uri) ?: return@runCatching false
                    coverCache.setCustomCoverToCache(target, stream)
                    target.cover_origin = CoverOrigins.CUSTOM
                    target.cover_last_modified = System.currentTimeMillis()
                    updateManga.await(
                        MangaUpdate(
                            id = target.id!!,
                            coverOrigin = CoverOrigins.CUSTOM,
                            coverLastModified = target.cover_last_modified,
                        ),
                    )
                    true
                }.getOrDefault(false)
            }
            busy = false
            Toast.makeText(context, if (ok) "Cover updated" else "Failed to update cover", Toast.LENGTH_SHORT).show()
            if (ok) {
                eu.kanade.tachiyomi.data.library.LibraryUpdateJob.updateMutableFlow.tryEmit(target.id)
                (context as? AppCompatActivity)?.finish()
            }
        }
    }

    LaunchedEffect(mangaId) {
        loading = true
        withContext(Dispatchers.IO) {
            val loaded = runCatching { getManga.awaitById(mangaId) }.getOrNull()
            manga = loaded
            candidates = if (loaded != null) runCatching { finder.findCandidates(loaded, 6) }.getOrDefault(emptyList()) else emptyList()
        }
        loading = false
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("Find another cover", style = MaterialTheme.typography.titleLarge)
            Text(manga?.title.orEmpty(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = { gallery.launch("image/*") }, enabled = manga != null && !busy) {
                Text("Choose from gallery")
            }
        }
        if (loading) {
            item { CircularProgressIndicator(modifier = Modifier.padding(top = 16.dp)) }
        } else if (candidates.isEmpty()) {
            item { Text("No other covers found.", modifier = Modifier.padding(top = 16.dp)) }
        } else {
            items(candidates) { candidate ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    AsyncImage(
                        model = candidate.url,
                        contentDescription = candidate.sourceName,
                        modifier = Modifier.size(width = 60.dp, height = 90.dp),
                    )
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(candidate.sourceName, style = MaterialTheme.typography.titleSmall)
                        Text(candidate.matchedTitle, style = MaterialTheme.typography.bodySmall)
                        Button(
                            onClick = {
                                val target = manga ?: return@Button
                                busy = true
                                scope.launch {
                                    val ok = runCatching { withContext(Dispatchers.IO) { finder.applyChosen(target, candidate) } }
                                        .getOrDefault(false)
                                    busy = false
                                    Toast.makeText(
                                        context,
                                        if (ok) "Cover updated" else "Could not load this cover",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    if (ok) (context as? AppCompatActivity)?.finish()
                                }
                            },
                            enabled = !busy,
                        ) { Text("Use this cover") }
                    }
                }
            }
        }
    }
}
