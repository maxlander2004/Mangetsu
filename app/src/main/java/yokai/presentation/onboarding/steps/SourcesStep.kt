package yokai.presentation.onboarding.steps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.compose.stringResource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.KotatsuCatalogueSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.i18n.MR
import yokai.presentation.theme.Size

/** Lets the user turn off built-in sources before the library is filled. */
internal class SourcesStep : OnboardingStep {

    override val isComplete: Boolean = true

    @Composable
    override fun Content() {
        val sourceManager = remember { runCatching { Injekt.get<SourceManager>() }.getOrNull() }
        val sources = remember { sourceManager?.getAllKotatsuSources().orEmpty() }
        var enabled by remember {
            mutableStateOf(
                sources.associate { source ->
                    source.id to (sourceManager?.isKotatsuSourceEnabled(source.id) ?: true)
                },
            )
        }

        Column(
            modifier = Modifier.padding(Size.medium).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Size.small),
        ) {
            Text(
                text = stringResource(MR.strings.onboarding_sources_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(MR.strings.onboarding_sources_description),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (sources.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.onboarding_sources_empty),
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(sources, key = { it.id }) { source ->
                        SourceToggleRow(
                            source = source,
                            checked = enabled[source.id] ?: true,
                            onCheckedChange = { checked ->
                                enabled = enabled + (source.id to checked)
                                sourceManager?.setKotatsuSourceEnabled(source.id, checked)
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SourceToggleRow(
        source: KotatsuCatalogueSource,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Checkbox) { onCheckedChange(!checked) }
                .semantics { contentDescription = source.name }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = onCheckedChange)
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
