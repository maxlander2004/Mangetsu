package yokai.presentation.settings.screen.advanced

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.icerock.moko.resources.compose.stringResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.compose.LocalBackPress
import eu.kanade.tachiyomi.util.compose.currentOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import yokai.i18n.MR
import yokai.presentation.AppBarType
import yokai.presentation.YokaiScaffold
import yokai.presentation.core.pinnedAppBarScrollBehavior

/** Shows the CHANGELOG.md that release builds bundle in assets. */
class ChangelogScreen : yokai.util.Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val backPress = LocalBackPress.currentOrThrow
        val text by produceState(initialValue = "") {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open("CHANGELOG.md").bufferedReader().use { it.readText() }
                }.getOrDefault("")
            }
        }

        YokaiScaffold(
            onNavigationIconClicked = backPress,
            title = stringResource(MR.strings.changelog_title),
            appBarType = AppBarType.SMALL,
            scrollBehavior = pinnedAppBarScrollBehavior(),
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = text.ifBlank { "..." },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
