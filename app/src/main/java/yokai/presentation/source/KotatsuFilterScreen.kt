package yokai.presentation.source

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import eu.kanade.tachiyomi.source.kotatsu.KotatsuFilterState
import eu.kanade.tachiyomi.ui.source.browse.KotatsuFilterController
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KotatsuFilterScreen(
    controller: KotatsuFilterController,
    source: KotatsuCatalogueSource?,
) {
    val options = controller.options

    // All state is created unconditionally at the top.
    var state by remember { mutableStateOf(controller.state) }
    fun update(s: KotatsuFilterState) { state = s; controller.state = s }

    if (controller.loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading filters…", color = MaterialTheme.colorScheme.onSurface)
        }
        return
    }
    controller.error?.let { err ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Filters are not available for this source right now", color = MaterialTheme.colorScheme.onSurface)
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { controller.load(force = true) }) { Text("Retry") }
            }
        }
        return
    }
    if (source == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Filters are not available for this source right now", color = MaterialTheme.colorScheme.onSurface)
        }
        return
    }
    val caps = source.kotatsuFilterCapabilities
    val opts = options
    if (opts == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Filters are not available for this source right now", color = MaterialTheme.colorScheme.onSurface)
        }
        return
    }

    if (controller.showMoreGenres) {
        MoreGenresScreen(
            opts = opts,
            caps = caps,
            state = state,
            onUpdate = { update(it) },
            onClose = { controller.showMoreGenres = false },
        )
        return
    }

    val sortOrders = source.kotatsuAvailableSortOrders.toList()

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Sorting
        if (sortOrders.isNotEmpty()) {
            DropdownSection(
                title = "Sorting order",
                options = sortOrders.map { it.name },
                selected = state.sort ?: sortOrders.first().name,
                onSelect = { update(state.copy(sort = it)) },
            )
        }

        // Language
        if (opts.availableLocales.isNotEmpty()) {
            DropdownSection(
                title = "Language",
                options = listOf("All languages") + opts.availableLocales.map { it.displayLanguage },
                selected = state.locale?.let { l -> opts.availableLocales.firstOrNull { it.toString() == l }?.displayLanguage } ?: "All languages",
                onSelect = { sel ->
                    val loc = if (sel == "All languages") null else opts.availableLocales.firstOrNull { it.displayLanguage == sel }?.toString()
                    update(state.copy(locale = loc))
                },
            )
        }

        // Original language
        if (caps.isOriginalLocaleSupported && opts.availableLocales.isNotEmpty()) {
            DropdownSection(
                title = "Original language",
                options = listOf("All languages") + opts.availableLocales.map { it.displayLanguage },
                selected = state.originalLocale?.let { l -> opts.availableLocales.firstOrNull { it.toString() == l }?.displayLanguage } ?: "All languages",
                onSelect = { sel ->
                    val loc = if (sel == "All languages") null else opts.availableLocales.firstOrNull { it.displayLanguage == sel }?.toString()
                    update(state.copy(originalLocale = loc))
                },
            )
        }

        // Genres
        if (opts.availableTags.isNotEmpty()) {
            val selectedFirst = opts.availableTags.filter { it.key in state.includedTags || it.key in state.excludedTags }
            val rest = opts.availableTags.filter { it.key !in state.includedTags && it.key !in state.excludedTags }.sortedBy { it.title.lowercase() }
            val shown = (selectedFirst + rest.take(12)).distinctBy { it.key }
            Text("Genres (${state.includedTags.size + state.excludedTags.size} selected)")
            if (caps.isTagsExclusionSupported) Text("tap again to exclude", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                shown.forEach { tag ->
                    val included = tag.key in state.includedTags
                    val excluded = tag.key in state.excludedTags
                    FilterChip(
                        selected = included || excluded,
                        onClick = {
                            update(
                                if (included) {
                                    if (caps.isTagsExclusionSupported) state.copy(includedTags = state.includedTags - tag.key, excludedTags = state.excludedTags + tag.key)
                                    else state.copy(includedTags = state.includedTags - tag.key)
                                } else if (excluded) {
                                    state.copy(excludedTags = state.excludedTags - tag.key)
                                } else {
                                    state.copy(includedTags = state.includedTags + tag.key)
                                }
                            )
                        },
                        label = { Text(tag.title) },
                    )
                }
            }
            TextButton(onClick = { controller.showMoreGenres = true }) { Text("More") }
        }

        // State
        if (opts.availableStates.isNotEmpty()) {
            Text("State")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                opts.availableStates.forEach { s ->
                    FilterChip(
                        selected = s.name in state.states,
                        onClick = {
                            update(
                                if (s.name in state.states) state.copy(states = state.states - s.name)
                                else state.copy(states = state.states + s.name)
                            )
                        },
                        label = { Text(s.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
        }

        // Content rating
        if (opts.availableContentRating.isNotEmpty()) {
            Text("Content rating")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                opts.availableContentRating.forEach { r ->
                    FilterChip(
                        selected = r.name in state.contentRatings,
                        onClick = {
                            update(
                                if (r.name in state.contentRatings) state.copy(contentRatings = state.contentRatings - r.name)
                                else state.copy(contentRatings = state.contentRatings + r.name)
                            )
                        },
                        label = { Text(r.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
        }

        // Content type
        if (opts.availableContentTypes.isNotEmpty()) {
            Text("Content type")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                opts.availableContentTypes.forEach { t ->
                    FilterChip(
                        selected = t.name in state.types,
                        onClick = {
                            update(
                                if (t.name in state.types) state.copy(types = state.types - t.name)
                                else state.copy(types = state.types + t.name)
                            )
                        },
                        label = { Text(t.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
        }

        // Demographic
        if (opts.availableDemographics.isNotEmpty()) {
            Text("Demographic")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                opts.availableDemographics.forEach { d ->
                    FilterChip(
                        selected = d.name in state.demographics,
                        onClick = {
                            update(
                                if (d.name in state.demographics) state.copy(demographics = state.demographics - d.name)
                                else state.copy(demographics = state.demographics + d.name)
                            )
                        },
                        label = { Text(d.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
        }

        // Year
        if (caps.isYearSupported) {
            if (caps.isYearRangeSupported) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = if (state.yearFrom == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.yearFrom.toString(),
                        onValueChange = { update(state.copy(yearFrom = it.toIntOrNull() ?: org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN)) },
                        label = { Text("Year from") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = if (state.yearTo == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.yearTo.toString(),
                        onValueChange = { update(state.copy(yearTo = it.toIntOrNull() ?: org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN)) },
                        label = { Text("Year to") },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                OutlinedTextField(
                    value = if (state.year == org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN) "" else state.year.toString(),
                    onValueChange = { update(state.copy(year = it.toIntOrNull() ?: org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN)) },
                    label = { Text("Year") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Author
        if (caps.isAuthorSearchSupported) {
            OutlinedTextField(
                value = state.author,
                onValueChange = { update(state.copy(author = it)) },
                label = { Text("Author") },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Bottom bar
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { controller.reset(); update(KotatsuFilterState()) }) { Text("Reset") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { controller.applyAndClose() }) { Text("Done") }
        }
    }
    }
}

@Composable
fun MoreGenresScreen(
    opts: MangaListFilterOptions,
    caps: org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities,
    state: KotatsuFilterState,
    onUpdate: (KotatsuFilterState) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val sorted = remember(opts, state.includedTags, state.excludedTags) {
        opts.availableTags.distinctBy { it.key }.sortedWith(compareBy({ it.key !in state.includedTags && it.key !in state.excludedTags }, { it.title.lowercase() }))
    }
    val filtered = remember(query, sorted) {
        if (query.isBlank()) sorted else sorted.filter { it.title.contains(query, ignoreCase = true) }
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Start typing the genre name") },
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) { Text("Close") }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${state.includedTags.size + state.excludedTags.size} selected")
            TextButton(onClick = {
                onUpdate(state.copy(includedTags = emptySet(), excludedTags = emptySet()))
            }) { Text("Clear") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(filtered, key = { it.key }) { tag ->
                val included = tag.key in state.includedTags
                val excluded = tag.key in state.excludedTags
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            val ns = when {
                                included -> if (caps.isTagsExclusionSupported) state.copy(includedTags = state.includedTags - tag.key, excludedTags = state.excludedTags + tag.key) else state.copy(includedTags = state.includedTags - tag.key)
                                excluded -> state.copy(excludedTags = state.excludedTags - tag.key)
                                else -> state.copy(includedTags = state.includedTags + tag.key)
                            }
                            onUpdate(ns)
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TriStateCheckbox(
                        state = when {
                            included -> ToggleableState.On
                            excluded -> ToggleableState.Indeterminate
                            else -> ToggleableState.Off
                        },
                        onClick = {
                            val ns = when {
                                included -> if (caps.isTagsExclusionSupported) state.copy(includedTags = state.includedTags - tag.key, excludedTags = state.excludedTags + tag.key) else state.copy(includedTags = state.includedTags - tag.key)
                                excluded -> state.copy(excludedTags = state.excludedTags - tag.key)
                                else -> state.copy(includedTags = state.includedTags + tag.key)
                            }
                            onUpdate(ns)
                        },
                    )
                    Text(tag.title, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
    }
}

@Composable
private fun DropdownSection(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Text(title)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(opt) },
                    onClick = { onSelect(opt); expanded = false },
                )
            }
        }
    }
}
