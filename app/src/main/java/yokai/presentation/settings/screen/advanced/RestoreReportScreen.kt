package yokai.presentation.settings.screen.advanced

import yokai.i18n.MR
import yokai.util.lang.getString

import dev.icerock.moko.resources.compose.stringResource

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import cafe.adriel.voyager.navigator.LocalNavigator
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreReport
import eu.kanade.tachiyomi.util.compose.LocalBackPress
import eu.kanade.tachiyomi.util.compose.currentOrThrow
import yokai.presentation.AppBarType
import yokai.presentation.YokaiScaffold
import yokai.presentation.core.pinnedAppBarScrollBehavior
import yokai.util.Screen

class RestoreReportScreen : Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val backPress = LocalBackPress.currentOrThrow
        val navigator = LocalNavigator.currentOrThrow
        val report = remember {
            val text = BackupRestoreReport.text(context)
            text.ifBlank { context.getString(MR.strings.restore_report_empty) }
        }

        YokaiScaffold(
            onNavigationIconClicked = backPress,
            title = stringResource(MR.strings.restore_report_title),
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
                Text(text = report, style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = {
                        val clipboard = context.getSystemService<ClipboardManager>()
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Mangetsu restore report", report))
                    },
                    modifier = Modifier.padding(top = 16.dp),
                ) {
                    Text(stringResource(MR.strings.restore_report_copy))
                }
            }
        }
    }
}
