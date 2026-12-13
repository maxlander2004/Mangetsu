package eu.kanade.tachiyomi.ui.extension

import android.view.View
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.KotatsuSourceItemBinding
import eu.kanade.tachiyomi.source.faviconUrlsFor
import eu.kanade.tachiyomi.source.loadSourceIcon
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder
import eu.kanade.tachiyomi.util.system.LocaleHelper
import coil3.dispose

class KotatsuSourceHolder(view: View, val adapter: ExtensionAdapter) :
    BaseFlexibleViewHolder(view, adapter) {

    private val binding = KotatsuSourceItemBinding.bind(view)

    private var current: KotatsuSourceItem? = null

    init {
        binding.sourceSwitch.setOnCheckedChangeListener { _, isChecked ->
            val item = current ?: return@setOnCheckedChangeListener
            if (item.enabled != isChecked) {
                adapter.kotatsuToggleListener?.invoke(item, isChecked)
            }
        }
    }

    fun bind(item: KotatsuSourceItem) {
        current = item
        binding.title.text = item.name
        binding.lang.text = LocaleHelper.getLocalizedDisplayName(item.lang)
        binding.sourceSwitch.isChecked = item.enabled

        binding.sourceImage.dispose()
        binding.sourceImage.setImageResource(R.drawable.ic_language_24dp)
        itemView.post {
            runCatching {
                val urls = faviconUrlsFor(item.baseUrl)
                if (urls.isNotEmpty()) {
                    binding.sourceImage.loadSourceIcon(urls, R.drawable.ic_language_24dp)
                }
            }
        }
    }
}
