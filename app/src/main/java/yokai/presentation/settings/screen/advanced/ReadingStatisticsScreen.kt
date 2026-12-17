package yokai.presentation.settings.screen.advanced

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.icerock.moko.resources.compose.stringResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.compose.LocalBackPress
import eu.kanade.tachiyomi.util.compose.currentOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.i18n.MR
import yokai.presentation.AppBarType
import yokai.presentation.YokaiScaffold
import yokai.presentation.core.pinnedAppBarScrollBehavior
import yokai.domain.history.interactor.GetHistory

class ReadingStatisticsScreen : yokai.util.Screen() {
    @Composable
    override fun Content() {
        val backPress = LocalBackPress.currentOrThrow
        var totalMillis by remember { mutableStateOf<Long?>(null) }

        LaunchedEffect(Unit) {
            totalMillis = runCatching {
                withContext(Dispatchers.IO) {
                    Injekt.get<GetHistory>().awaitTotalReadDuration()
                }
            }.getOrDefault(0L)
        }

        YokaiScaffold(
            onNavigationIconClicked = backPress,
            title = stringResource(MR.strings.reading_statistics),
            appBarType = AppBarType.SMALL,
            scrollBehavior = pinnedAppBarScrollBehavior(),
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.total_reading_time),
                    style = MaterialTheme.typography.titleMedium,
                )
                val millis = totalMillis
                if (millis == null) {
                    Text(text = "...", style = MaterialTheme.typography.bodyLarge)
                } else if (millis <= 0L) {
                    Text(
                        text = stringResource(MR.strings.no_reading_history),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                } else {
                    val totalMinutes = millis / 60000L
                    val hours = totalMinutes / 60L
                    val minutes = totalMinutes % 60L
                    val value = if (hours > 0) {
                        stringResource(MR.strings.reading_time_hours_minutes, hours, minutes)
                    } else {
                        stringResource(MR.strings.reading_time_minutes, minutes)
                    }
                    Text(text = value, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
