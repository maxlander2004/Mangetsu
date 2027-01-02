package eu.kanade.tachiyomi.ui.setting.controllers

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import eu.kanade.tachiyomi.R

class SettingsHomeHeaderPreference(context: Context) : Preference(context) {

    var onSearch: ((String) -> Unit)? = null
    var onDownloads: (() -> Unit)? = null
    var onTracking: (() -> Unit)? = null
    var onLibrary: (() -> Unit)? = null
    var onBrowse: (() -> Unit)? = null

    init {
        layoutResource = R.layout.settings_home_header
        isSelectable = false
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val root = holder.itemView

        bindTile(root, R.id.settings_tile_downloads, onDownloads)
        bindTile(root, R.id.settings_tile_appearance, onTracking)
        bindTile(root, R.id.settings_tile_library, onLibrary)
        bindTile(root, R.id.settings_tile_reader, onBrowse)
    }

    private fun bindTile(root: View, id: Int, action: (() -> Unit)?) {
        root.findViewById<View>(id)?.setOnClickListener { action?.invoke() }
    }
}
