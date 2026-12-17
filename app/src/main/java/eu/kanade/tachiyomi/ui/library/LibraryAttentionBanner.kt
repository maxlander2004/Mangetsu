package eu.kanade.tachiyomi.ui.library

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.library.LibraryCoverSyncJob
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.kotatsu.SourceHealthStore
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import yokai.i18n.MR
import yokai.util.lang.getString

/** Callback hooks the banner needs from the library screen. */
interface LibraryAttentionActions {
    fun openSourceMigration(sourceId: Long)
}

fun View.addLibraryAttentionBanner(
    actions: LibraryAttentionActions,
    sourceManager: SourceManager,
) = with(context) {
    val root = this@addLibraryAttentionBanner as? CoordinatorLayout ?: return@with
    val banner = LayoutInflater.from(context).inflate(R.layout.view_library_attention_banner, root, false)
    val density = resources.displayMetrics.density
    val params = CoordinatorLayout.LayoutParams(
        CoordinatorLayout.LayoutParams.MATCH_PARENT,
        CoordinatorLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
        gravity = Gravity.TOP
        topMargin = (56 * density).toInt()
    }
    root.addView(banner, params)

    val title = banner.findViewById<TextView>(R.id.attention_title)
    val summary = banner.findViewById<TextView>(R.id.attention_summary)
    val coverChip = banner.findViewById<TextView>(R.id.attention_cover_chip)
    val migrateButton = banner.findViewById<Button>(R.id.attention_migrate)
    val webViewButton = banner.findViewById<Button>(R.id.attention_webview)
    title.text = getString(MR.strings.sources_need_attention)
    coverChip.text = getString(MR.strings.cover_sync_running)
    migrateButton.text = getString(MR.strings.source_migrate_action)
    migrateButton.contentDescription = getString(MR.strings.source_migrate_action_description)
    webViewButton.text = getString(MR.strings.open_in_web_view_action)
    webViewButton.contentDescription = getString(MR.strings.open_in_web_view_action_description)

    fun refresh() {
        val unhealthy = sourceManager.getAllKotatsuSources()
            .filter { SourceHealthStore.isUnhealthy(context, it.id) }
        val coverRunning = LibraryCoverSyncJob.isRunning(context)
        banner.isVisible = unhealthy.isNotEmpty() || coverRunning
        coverChip.isVisible = coverRunning
        if (unhealthy.isEmpty()) {
            summary.text = ""
            title.isVisible = false
            summary.isVisible = false
            migrateButton.isVisible = false
            webViewButton.isVisible = false
        } else {
            title.isVisible = true
            summary.isVisible = true
            val names = unhealthy.joinToString(", ") { it.name }
            summary.text = getString(MR.strings.sources_need_attention_summary, names)
            banner.contentDescription = getString(MR.strings.library_attention_banner_description) + ": " + names
            migrateButton.isVisible = true
            webViewButton.isVisible = true
            title.isVisible = true
            migrateButton.setOnClickListener {
                actions.openSourceMigration(unhealthy.first().id)
            }
            webViewButton.setOnClickListener {
                val source = unhealthy.first()
                startActivity(WebViewActivity.newIntent(context, source.baseUrl, source.id, source.name))
            }
        }
    }
    refresh()
    banner.setOnClickListener { refresh() }
}
