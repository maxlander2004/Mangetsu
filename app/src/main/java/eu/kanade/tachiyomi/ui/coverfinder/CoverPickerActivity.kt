package eu.kanade.tachiyomi.ui.coverfinder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.cover.CoverCandidate
import eu.kanade.tachiyomi.data.cover.CoverApplyResult
import eu.kanade.tachiyomi.data.cover.CoverApplyFailure
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverMatchBadge
import eu.kanade.tachiyomi.data.cover.CoverOrigins
import eu.kanade.tachiyomi.data.cover.CoverSearchQueries
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.util.system.setThemeByPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.manga.interactor.GetManga
import yokai.domain.manga.models.MangaUpdate
import yokai.domain.manga.interactor.UpdateManga
import yokai.presentation.theme.AppComposeScreen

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
                            title = { Text("Find cover from other sources") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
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

/** Remembers the last search words and source choice per title for this session. */
object CoverSearchSession {
    private val queries = mutableMapOf<Long, String>()
    private val sources = mutableMapOf<Long, Set<String>>()

    fun queryFor(mangaId: Long): String? = queries[mangaId]
    fun rememberQuery(mangaId: Long, query: String) {
        queries[mangaId] = query
    }

    fun sourcesFor(mangaId: Long): Set<String>? = sources[mangaId]
    fun rememberSources(mangaId: Long, selected: Set<String>) {
        sources[mangaId] = selected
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
    var query by remember { mutableStateOf("") }
    var chips by remember { mutableStateOf<List<String>>(emptyList()) }
    var sources by remember { mutableStateOf<List<CoverFinder.ManualSource>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var events by remember { mutableStateOf<Map<String, CoverFinder.ManualSearchEvent>>(emptyMap()) }
    var pending by remember { mutableStateOf<Set<String>>(emptySet()) }
    var searching by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<CoverCandidate?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    fun finishNow() {
        (context as? AppCompatActivity)?.finish()
    }

    fun search() {
        val target = manga ?: return
        val clean = query.trim().ifBlank { target.title }
        CoverSearchSession.rememberQuery(mangaId, clean)
        CoverSearchSession.rememberSources(mangaId, selected)
        searchJob?.cancel()
        events = emptyMap()
        pending = selected
        searching = true
        searchJob = scope.launch {
            finder.manualSearch(target, clean, selected).collect { event ->
                events = events + (event.source.key to event)
                pending = pending - event.source.key
            }
            searching = false
        }
    }

    fun save(candidate: CoverCandidate) {
        val target = manga ?: return
        if (busy) return
        busy = true
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { finder.applyChosen(target, candidate) } }
                .getOrDefault(CoverApplyResult.Failed(CoverApplyFailure.NETWORK))
            busy = false
            val ok = result is CoverApplyResult.Saved
            toast(if (ok) "Cover saved" else "Could not load this cover")
            if (ok) finishNow()
        }
    }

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
            toast(if (ok) "Cover saved" else "Failed to update cover")
            if (ok) {
                LibraryUpdateJob.updateMutableFlow.tryEmit(target.id)
                finishNow()
            }
        }
    }

    LaunchedEffect(mangaId) {
        val loaded = withContext(Dispatchers.IO) { runCatching { getManga.awaitById(mangaId) }.getOrNull() }
        manga = loaded
        if (loaded != null) {
            query = CoverSearchSession.queryFor(mangaId) ?: loaded.title
            chips = CoverSearchQueries.chips(loaded.title, altTitles(loaded))
            sources = withContext(Dispatchers.IO) { finder.manualSources() }
            selected = CoverSearchSession.sourcesFor(mangaId) ?: sources.map { it.key }.toSet()
            search()
        }
    }
    DisposableEffect(Unit) {
        onDispose { searchJob?.cancel() }
    }

    val results = events.values
        .flatMap { it.candidates }
        .distinctBy { it.url }
        .sortedByDescending { it.score }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text(manga?.title.orEmpty(), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search words") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (chips.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    items(chips) { chip ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                query = chip
                                search()
                            },
                            label = { Text(chip, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Button(onClick = { search() }, enabled = !searching && manga != null) { Text("Search") }
                if (searching) CircularProgressIndicator(modifier = Modifier.size(24.dp).align(Alignment.CenterVertically))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                TextButton(onClick = { selected = sources.map { it.key }.toSet() }) { Text("Select all") }
                TextButton(onClick = {
                    selected = sources.filter { it.kind == CoverFinder.ManualSourceKind.DATABASE }
                        .map { it.key }
                        .toSet()
                }) { Text("Only databases") }
                TextButton(onClick = { gallery.launch("image/*") }, enabled = !busy) { Text("Gallery") }
                TextButton(onClick = { showPaste = true }) { Text("Paste image link") }
            }
            if (sources.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 4.dp),
                ) {
                    items(sources, key = { it.key }) { source ->
                        FilterChip(
                            selected = source.key in selected,
                            onClick = {
                                selected = if (source.key in selected) selected - source.key else selected + source.key
                                CoverSearchSession.rememberSources(mangaId, selected)
                            },
                            label = { Text(source.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }

        if (results.isNotEmpty()) {
            item {
                Text(
                    "Results (${results.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
            }
            items(results.chunked(3)) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    row.forEach { candidate ->
                        CoverResultTile(candidate, Modifier.weight(1f)) { preview = candidate }
                    }
                    repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }

        item {
            Text(
                "Sources",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            val statuses = sources
                .filter { it.key in selected }
                .sortedBy { it.name }
            statuses.forEach { source ->
                val event = events[source.key]
                val text = when {
                    event == null && source.key in pending -> "${source.name}: searching…"
                    event == null -> "${source.name}: not searched"
                    event.failed -> "${source.name}: ${event.status}. Retry"
                    else -> "${source.name}: ${event.status}"
                }
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (event?.failed == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
        }
    }

    preview?.let { candidate ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(candidate.matchedTitle) },
            text = {
                Column {
                    AsyncImage(
                        model = candidate.url,
                        contentDescription = candidate.sourceName,
                        modifier = Modifier.fillMaxWidth().size(width = 200.dp, height = 300.dp),
                    )
                    Text("${candidate.sourceName} • ${CoverMatchBadge.label(candidate.score)}")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chosen = candidate
                        preview = null
                        save(chosen)
                    },
                    enabled = !busy,
                ) { Text("Use this cover") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } },
        )
    }

    if (showPaste) {
        AlertDialog(
            onDismissRequest = { showPaste = false },
            title = { Text("Paste image link") },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    label = { Text("https://…") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val url = pasteText.trim()
                        showPaste = false
                        val target = manga ?: return@Button
                        busy = true
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) { finder.applyChosenUrl(target, url) }
                            }.getOrDefault(CoverApplyResult.Failed(CoverApplyFailure.NETWORK))
                            busy = false
                            val ok = result is CoverApplyResult.Saved
                            toast(if (ok) "Cover saved" else "This link is not a usable image (150 px wide at least)")
                            if (ok) finishNow()
                        }
                    },
                    enabled = !busy && pasteText.isNotBlank(),
                ) { Text("Use this cover") }
            },
            dismissButton = { TextButton(onClick = { showPaste = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CoverResultTile(
    candidate: CoverCandidate,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(modifier = modifier) {
        Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
            AsyncImage(
                model = candidate.url,
                contentDescription = candidate.matchedTitle,
                modifier = Modifier.fillMaxWidth().size(width = 100.dp, height = 150.dp),
            )
        }
        Text(
            candidate.sourceName,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            candidate.matchedTitle,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            CoverMatchBadge.label(candidate.score),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

private fun altTitles(manga: Manga): List<String> =
    manga.alt_title?.split(";", "|", ",")?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
