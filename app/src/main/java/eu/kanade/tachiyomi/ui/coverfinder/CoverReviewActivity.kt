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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.data.cover.CoverCandidate
import eu.kanade.tachiyomi.data.cover.CoverFinder
import eu.kanade.tachiyomi.data.cover.CoverMatchBadge
import eu.kanade.tachiyomi.data.cover.CoverProposal
import eu.kanade.tachiyomi.data.cover.CoverProposalRules
import eu.kanade.tachiyomi.data.cover.CoverProposalStore
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.util.system.setThemeByPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import yokai.domain.manga.interactor.GetManga
import yokai.presentation.theme.AppComposeScreen

class CoverReviewActivity : AppCompatActivity() {
    private val preferences: PreferencesHelper by injectLazy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setThemeByPref(preferences)
        setContent {
            AppComposeScreen {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Review matches") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        CoverReviewScreen()
                    }
                }
            }
        }
    }

    companion object {
        fun newIntent(context: Context) = Intent(context, CoverReviewActivity::class.java)
    }
}

@Composable
fun CoverReviewScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val finder: CoverFinder = remember { Injekt.get() }
    val getManga: GetManga = remember { Injekt.get() }
    var proposals by remember { mutableStateOf(CoverProposalStore.load(context).proposals) }
    var busy by remember { mutableStateOf(false) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    fun persist(next: List<CoverProposal>) {
        proposals = next
        val data = CoverProposalStore.load(context).copy(proposals = next)
        CoverProposalStore.save(context, data)
    }

    suspend fun applyOne(proposal: CoverProposal, candidateUrl: String): eu.kanade.tachiyomi.data.cover.CoverApplyResult {
        val manga = withContext(Dispatchers.IO) { runCatching { getManga.awaitById(proposal.mangaId) }.getOrNull() }
            ?: return eu.kanade.tachiyomi.data.cover.CoverApplyResult.Failed(eu.kanade.tachiyomi.data.cover.CoverApplyFailure.NETWORK)
        val candidate = proposal.candidates.firstOrNull { it.url == candidateUrl }
            ?: return eu.kanade.tachiyomi.data.cover.CoverApplyResult.Failed(eu.kanade.tachiyomi.data.cover.CoverApplyFailure.SOURCE_NOT_FOUND)
        return withContext(Dispatchers.IO) {
            runCatching {
                finder.applyChosen(
                    manga,
                    CoverCandidate(
                        url = candidate.url,
                        sourceName = candidate.sourceName,
                        origin = candidate.origin,
                        matchedTitle = candidate.matchedTitle,
                        score = candidate.score,
                        step = eu.kanade.tachiyomi.data.cover.CoverStep.OTHER_SOURCE,
                        sourceId = candidate.sourceId,
                    ),
                )
            }.getOrDefault(eu.kanade.tachiyomi.data.cover.CoverApplyResult.Failed(eu.kanade.tachiyomi.data.cover.CoverApplyFailure.NETWORK))
        }
    }

    fun accept(proposal: CoverProposal, candidateUrl: String) {
        if (busy) return
        busy = true
        scope.launch {
            val result = applyOne(proposal, candidateUrl)
            busy = false
            if (result is eu.kanade.tachiyomi.data.cover.CoverApplyResult.Saved) {
                persist(proposals.filterNot { it.mangaId == proposal.mangaId })
                toast("Cover saved")
            } else {
                val reason = (result as? eu.kanade.tachiyomi.data.cover.CoverApplyResult.Failed)?.reason?.name ?: ""
                toast("Could not load this cover: $reason")
            }
        }
    }

    fun acceptAll() {
        if (busy) return
        val accepted = CoverProposalRules.acceptAllBest(proposals)
        if (accepted.isEmpty()) {
            toast("No close or exact matches")
            return
        }
        busy = true
        scope.launch {
            var saved = 0
            var failed = 0
            for (proposal in accepted) {
                val manga = withContext(Dispatchers.IO) { runCatching { getManga.awaitById(proposal.mangaId) }.getOrNull() }
                if (manga == null) { failed++; continue }
                val cands = proposal.candidates.map { c ->
                    CoverCandidate(
                        url = c.url,
                        sourceName = c.sourceName,
                        origin = c.origin,
                        matchedTitle = c.matchedTitle,
                        score = c.score,
                        step = eu.kanade.tachiyomi.data.cover.CoverStep.OTHER_SOURCE,
                        sourceId = c.sourceId,
                    )
                }
                val result = withContext(Dispatchers.IO) { finder.applyChosenAny(manga, cands) }
                if (result is eu.kanade.tachiyomi.data.cover.CoverApplyResult.Saved) {
                    saved++
                    persist(proposals.filterNot { it.mangaId == proposal.mangaId })
                } else {
                    failed++
                }
            }
            busy = false
            toast(if (failed == 0) "Saved $saved covers" else "Saved $saved covers, $failed failed")
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Review matches", style = MaterialTheme.typography.titleLarge)
        Text(
            "Nothing is applied until you tap a cover.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { acceptAll() },
                enabled = !busy && proposals.isNotEmpty(),
            ) { Text("Accept all best matches") }
            if (busy) CircularProgressIndicator(modifier = Modifier.size(24.dp))
        }
        if (proposals.isEmpty()) {
            Text("No matches to review.", modifier = Modifier.padding(top = 24.dp))
            return@Column
        }
        LazyColumn(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
            items(proposals, key = { it.mangaId }) { proposal ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text(proposal.title, style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        proposal.candidates.take(3).forEach { candidate ->
                            Column(modifier = Modifier.weight(1f)) {
                                Button(
                                    onClick = { accept(proposal, candidate.url) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    AsyncImage(
                                        model = candidate.url,
                                        contentDescription = candidate.matchedTitle,
                                        modifier = Modifier.fillMaxWidth().size(width = 90.dp, height = 130.dp),
                                    )
                                }
                                Text(
                                    candidate.sourceName,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    CoverMatchBadge.label(candidate.score),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        repeat(3 - proposal.candidates.take(3).size) { Box(Modifier.weight(1f)) }
                    }
                    TextButton(
                        onClick = { persist(proposals.filterNot { it.mangaId == proposal.mangaId }) },
                    ) { Text("Skip") }
                }
            }
        }
    }
}
