package eu.kanade.tachiyomi.ui.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import dev.icerock.moko.resources.compose.stringResource
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.setThemeByPref
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.core.AppLinks
import yokai.util.lang.getString
import yokai.i18n.MR
import yokai.presentation.onboarding.InfoScreen
import yokai.presentation.theme.Size
import yokai.presentation.theme.YokaiTheme

class CrashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The app may not be fully ready here, so a missing preference must not crash us.
        val preferences = runCatching { Injekt.get<PreferencesHelper>() }.getOrNull()
        preferences?.let { runCatching { setThemeByPref(it) } }

        val exception = GlobalExceptionHandler.getThrowableFromIntent(intent, this)

        setContent {
            val scope = rememberCoroutineScope()
            val context = LocalContext.current
            val reportText = remember(exception) { buildReport(exception) }

            YokaiTheme {
                InfoScreen(
                    icon = Icons.Outlined.BugReport,
                    headingText = stringResource(MR.strings.crash_screen_title),
                    subtitleText = stringResource(MR.strings.crash_screen_description, stringResource(MR.strings.app_name)),
                    acceptText = stringResource(MR.strings.dump_crash_logs),
                    onAcceptClick = {
                        scope.launch {
                            val uri = CrashLogUtil(context).dumpLogs(exception)
                            if (uri == null) {
                                context.toast(context.getString(MR.strings.crash_log_failed))
                                return@launch
                            }

                            context.toast(MR.strings.crash_log_saved)
                            copyReport(context, reportText)
                            shareLog(context, uri)
                        }
                    },
                    canAccept = true,
                    rejectText = stringResource(MR.strings.crash_screen_restart_application),
                    onRejectClick = {
                        finishAffinity()
                        startActivity(Intent(this@CrashActivity, MainActivity::class.java))
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .padding(vertical = Size.small)
                            .clip(MaterialTheme.shapes.small)
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Text(
                            text = exception?.message ?: exception?.toString() ?: "No stack trace",
                            fontSize = MaterialTheme.typography.bodySmall.fontSize,
                            modifier = Modifier.padding(all = Size.small),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(
                        modifier = Modifier.padding(vertical = Size.small),
                        verticalArrangement = Arrangement.spacedBy(Size.small),
                    ) {
                        OutlinedButton(
                            onClick = {
                                copyReport(context, reportText)
                                context.toast(context.getString(MR.strings.crash_report_copied))
                            },
                        ) {
                            Text(text = "Copy")
                        }
                        OutlinedButton(
                            onClick = {
                                copyReport(context, reportText)
                                context.toast(context.getString(MR.strings.crash_report_copied))
                                context.openInBrowser(issueUrl(reportText))
                            },
                        ) {
                            Text(text = stringResource(MR.strings.crash_report_on_github))
                        }
                    }
                }
            }
        }
    }

    /** Device info plus the full stack trace, used for the clipboard and the issue body. */
    private fun buildReport(exception: Throwable?): String = buildString {
        append(CrashLogUtil(this@CrashActivity).getDebugInfo())
        append("\n\n")
        append(exception?.stackTraceToString() ?: "No stack trace")
    }

    private fun copyReport(context: android.content.Context, reportText: String) {
        val clipboard = context.getSystemService<ClipboardManager>() ?: return
        val label = context.getString(MR.strings.crash_screen_title)
        runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(label, reportText)) }
    }

    private fun shareLog(context: android.content.Context, uri: Uri) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(share, context.getString(MR.strings.share))
        runCatching { context.startActivity(chooser) }
    }

    /** Issue page with the report in the body, cut down so the URL stays usable. */
    private fun issueUrl(reportText: String): String = Uri.parse(AppLinks.NEW_ISSUE_URL)
        .buildUpon()
        .appendQueryParameter("body", reportText.take(MAX_BODY_LENGTH))
        .build()
        .toString()

    companion object {
        private const val MAX_BODY_LENGTH = 6_000
    }
}
