package yokai.presentation.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.StateFlow

data class ExtensionSourceUiModel(
    val key: String,
    val name: String,
    val domain: String?,
    val faviconUrl: String?,
    val isEnabled: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KotatsuExtensionsScreen(
    sourcesFlow: StateFlow<List<ExtensionSourceUiModel>>,
    onToggleSource: (key: String, enabled: Boolean) -> Unit,
    onEnableAll: () -> Unit,
    onDisableAll: () -> Unit,
    onNavigateBack: (() -> Unit)? = null,
) {
    val sources by sourcesFlow.collectAsState()
    var query by remember { mutableStateOf("") }

    val filteredSources = remember(sources, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) sources
        else sources.filter {
            it.name.lowercase().contains(q) ||
                it.key.lowercase().contains(q) ||
                (it.domain?.lowercase()?.contains(q) == true)
        }
    }

    val enabledCount = remember(sources) { sources.count { it.isEnabled } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Extensions / Catalog", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "$enabledCount of ${sources.size} enabled",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    if (onNavigateBack != null) {
                        Text(
                            text = "←",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .clickable(onClick = onNavigateBack),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDisableAll,
                    modifier = Modifier.weight(1f),
                    enabled = enabledCount > 0,
                ) {
                    Text("Disable All")
                }
                Button(
                    onClick = onEnableAll,
                    modifier = Modifier.weight(1f),
                    enabled = enabledCount < sources.size,
                ) {
                    Text("Enable All")
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                placeholder = { Text("Filter parsers (e.g. MangaDex)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
            )

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(
                    items = filteredSources,
                    key = { it.key },
                ) { item ->
                    ExtensionSourceRow(
                        item = item,
                        onCheckedChange = { checked -> onToggleSource(item.key, checked) },
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 72.dp))
                }
            }
        }
    }
}

@Composable
private fun ExtensionSourceRow(
    item: ExtensionSourceUiModel,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!item.isEnabled) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceFaviconAvatar(
            name = item.name,
            faviconUrl = item.faviconUrl,
        )

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.domain ?: item.key,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Switch(
            checked = item.isEnabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SourceFaviconAvatar(
    name: String,
    faviconUrl: String?,
) {
    val fallbackLetter = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    var loadFailed by remember(faviconUrl) { mutableStateOf(faviconUrl.isNullOrBlank()) }

    if (!loadFailed && faviconUrl != null) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            AsyncImage(
                model = faviconUrl,
                contentDescription = "$name icon",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape),
                onError = { loadFailed = true },
            )
        }
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = fallbackLetter,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}