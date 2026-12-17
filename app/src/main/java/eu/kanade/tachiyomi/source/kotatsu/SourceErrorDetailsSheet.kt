package eu.kanade.tachiyomi.source.kotatsu

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.getSystemService
import com.google.android.material.bottomsheet.BottomSheetDialog
import eu.kanade.tachiyomi.util.system.openInBrowser
import java.net.URLEncoder
import yokai.i18n.MR
import yokai.util.lang.getString

/** Shows the real error, URL and HTTP code with Copy and Report on GitHub actions. */
fun showSourceErrorDetails(
    context: Context,
    sourceName: String,
    url: String?,
    error: Throwable,
) {
    val fullText = buildSourceErrorText(context, sourceName, url, error)
    val dialog = BottomSheetDialog(context)
    val density = context.resources.displayMetrics.density
    val pad = (20 * density).toInt()
    val layout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)
        gravity = Gravity.CENTER_HORIZONTAL
    }
    val title = TextView(context).apply {
        text = context.getString(MR.strings.error_details)
        textSize = 20f
    }
    val body = TextView(context).apply {
        text = fullText
        textSize = 14f
        setTextIsSelectable(true)
        setPadding(0, pad / 2, 0, pad / 2)
    }
    val copy = Button(context).apply {
        text = context.getString(MR.strings.copy_value)
        contentDescription = context.getString(MR.strings.copy_value)
        minHeight = (48 * density).toInt()
        setOnClickListener {
            val clipboard = context.getSystemService<ClipboardManager>()
            clipboard?.setPrimaryClip(ClipData.newPlainText(title.text, fullText))
        }
    }
    val report = Button(context).apply {
        text = context.getString(MR.strings.error_details_report_github)
        contentDescription = text
        minHeight = (48 * density).toInt()
        setOnClickListener {
            context.openInBrowser(buildReportUrl(context, sourceName, url, error))
        }
    }
    val close = Button(context).apply {
        text = context.getString(MR.strings.close)
        minHeight = (48 * density).toInt()
        setOnClickListener { dialog.dismiss() }
    }
    layout.addView(title)
    layout.addView(body)
    layout.addView(copy)
    layout.addView(report)
    layout.addView(close)
    dialog.setContentView(layout)
    dialog.show()
}

private fun buildSourceErrorText(
    context: Context,
    sourceName: String,
    url: String?,
    error: Throwable,
): String {
    val cause = error.cause ?: error
    val httpCode = extractHttpCode(error) ?: extractHttpCode(cause) ?: "-"
    val realUrl = url?.takeIf { it.isNotBlank() }
        ?: Regex("https?://\\S+").find(error.message.orEmpty())?.value
        ?: "-"
    return buildString {
        appendLine(context.getString(MR.strings.error_details_source, sourceName))
        appendLine(context.getString(MR.strings.error_details_url, realUrl))
        appendLine(context.getString(MR.strings.error_details_http, httpCode))
        appendLine(context.getString(MR.strings.error_details_message, error.toReadableMessage()))
        appendLine(error.detailMessage())
        if (cause !== error) appendLine(cause.detailMessage())
    }.trim()
}

private fun extractHttpCode(error: Throwable): String? {
    val text = error.message.orEmpty()
    val match = Regex("HTTP\\s*(\\d{3})").find(text)
        ?: Regex("\\b(4\\d{2}|5\\d{2})\\b").find(text)
    return match?.groupValues?.getOrNull(1) ?: match?.value
}

private fun buildReportUrl(
    context: Context,
    sourceName: String,
    url: String?,
    error: Throwable,
): String {
    val cause = error.cause ?: error
    val httpCode = extractHttpCode(error) ?: extractHttpCode(cause) ?: "-"
    val realUrl = url?.takeIf { it.isNotBlank() } ?: "-"
    val title = context.getString(MR.strings.error_details_report_title, sourceName)
    val body = context.getString(
        MR.strings.error_details_report_body,
        sourceName,
        realUrl,
        httpCode,
        error.detailMessage(),
    )
    return "https://github.com/maxlander2004/Mangetsu/issues/new?title=" +
        Uri.encode(title) + "&body=" + Uri.encode(body) + "&labels=source-error"
}

@Suppress("unused")
private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
