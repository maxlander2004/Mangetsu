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
    var onAppearance: (() -> Unit)? = null
    var onLibrary: (() -> Unit)? = null
    var onBackup: (() -> Unit)? = null

    init {
        layoutResource = R.layout.settings_home_header
        isSelectable = false
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val root = holder.itemView
        val search = root.findViewById<EditText>(R.id.settings_home_search)
        (search.tag as? TextWatcher)?.let { search.removeTextChangedListener(it) }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                onSearch?.invoke(s?.toString().orEmpty())
            }
        }
        search.tag = watcher
        search.addTextChangedListener(watcher)

        bindTile(root, R.id.settings_tile_downloads, onDownloads)
        bindTile(root, R.id.settings_tile_appearance, onAppearance)
        bindTile(root, R.id.settings_tile_library, onLibrary)
        bindTile(root, R.id.settings_tile_backup, onBackup)
    }

    private fun bindTile(root: View, id: Int, action: (() -> Unit)?) {
        root.findViewById<View>(id)?.setOnClickListener { action?.invoke() }
    }
}
