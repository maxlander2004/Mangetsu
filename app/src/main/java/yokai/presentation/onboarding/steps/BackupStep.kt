package yokai.presentation.onboarding.steps

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.icerock.moko.resources.compose.stringResource
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.injectLazy
import yokai.domain.storage.StoragePreferences
import yokai.i18n.MR
import yokai.presentation.component.preference.storageLocationText
import yokai.presentation.settings.screen.data.storageLocationPicker
import yokai.presentation.theme.Size
import yokai.util.lang.getString

/**
 * First onboarding step: bring an existing library back, or start fresh.
 * Also forces the user to pick a storage folder before continuing.
 */
internal class BackupStep : OnboardingStep {

    override val isComplete: Boolean = true

    private val storagePreferences: StoragePreferences by injectLazy()

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        var busy by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<PendingRestore?>(null) }

        val picker = rememberLauncherForActivityResult(
            object : ActivityResultContracts.GetContent() {
                override fun createIntent(context: Context, input: String): Intent {
                    val intent = super.createIntent(context, input)
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    return Intent.createChooser(intent, context.getString(MR.strings.select_backup_file))
                }
            },
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true
            scope.launch(Dispatchers.IO) {
                val result = runCatching { BackupFileValidator().validate(context, uri) }
                withContext(Dispatchers.Main) {
                    busy = false
                    pending = PendingRestore(uri, result.getOrNull(), result.exceptionOrNull())
                }
            }
        }

        val storagePicker = storageLocationPicker(storagePreferences.baseStorageDirectory())

        Column(
            modifier = Modifier.padding(Size.medium).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Size.medium),
        ) {
            Text(
                text = stringResource(
                    MR.strings.onboarding_storage_info,
                    context.getString(MR.strings.app_name),
                    storageLocationText(storagePreferences.baseStorageDirectory()),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )

            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    try {
                        storagePicker.launch(null)
                    } catch (e: Exception) {
                        context.toast(MR.strings.file_picker_error)
                    }
                },
            ) {
                Text(stringResource(MR.strings.onboarding_storage_action_select))
            }

            Text(
                text = stringResource(MR.strings.onboarding_backup_description),
                style = MaterialTheme.typography.bodyMedium,
            )

            if (busy) {
                CircularProgressIndicator(modifier = Modifier.padding(Size.small))
            } else {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { picker.launch("*/*") },
                ) {
                    Text(stringResource(MR.strings.onboarding_backup_action))
                }
            }

            Text(
                text = stringResource(MR.strings.onboarding_backup_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        pending?.let { item ->
            RestoreConfirmDialog(
                context = context,
                item = item,
                onDismiss = { pending = null },
            )
        }
    }

    private data class PendingRestore(
        val uri: Uri,
        val results: BackupFileValidator.Results?,
        val error: Throwable?,
    )

    @Composable
    private fun RestoreConfirmDialog(
        context: Context,
        item: PendingRestore,
        onDismiss: () -> Unit,
    ) {
        val results = item.results
        if (results == null) {
            AlertDialog(
                onDismissRequest = onDismiss,
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(MR.strings.close))
                    }
                },
                title = { Text(stringResource(MR.strings.invalid_backup_file)) },
                text = { Text(item.error?.message ?: "") },
            )
            return
        }

        var message = stringResource(MR.strings.restore_content_full)
        if (results.missingSources.isNotEmpty()) {
            message += "\n\n" + stringResource(MR.strings.restore_missing_sources) + "\n" +
                results.missingSources.joinToString("\n") { "- $it" }
        }
        if (results.missingTrackers.isNotEmpty()) {
            message += "\n\n" + stringResource(MR.strings.restore_missing_trackers) + "\n" +
                results.missingTrackers.joinToString("\n") { "- $it" }
        }

        AlertDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    onClick = {
                        context.toast(MR.strings.restoring_backup)
                        BackupRestoreJob.start(context, item.uri)
                        onDismiss()
                    },
                ) {
                    Text(stringResource(MR.strings.restore))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(MR.strings.cancel))
                }
            },
            title = { Text(stringResource(MR.strings.restore_backup)) },
            text = { Text(message) },
        )
    }
}