package eu.kanade.tachiyomi.ui.source

import android.content.res.ColorStateList
import android.view.View
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import yokai.i18n.MR
import yokai.util.lang.getString
import dev.icerock.moko.resources.compose.stringResource
import coil3.dispose
import coil3.load
import eu.kanade.tachiyomi.databinding.SourceItemBinding
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.icon
import eu.kanade.tachiyomi.source.includeLangInName
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.view.compatToolTipText
import android.R as AR

class SourceHolder(view: View, val adapter: SourceAdapter) :
    BaseFlexibleViewHolder(view, adapter) {

    val binding = SourceItemBinding.bind(view)

    init {
        binding.sourcePin.setOnClickListener {
            adapter.sourceListener.onPinClick(flexibleAdapterPosition)
        }
        binding.sourceLatest.setOnClickListener {
            adapter.sourceListener.onLatestClick(flexibleAdapterPosition)
        }
    }

    fun bind(item: SourceItem) {
        val source = item.source
        // setCardEdges(item)

        val underPinnedSection = item.header?.code?.equals(SourcePresenter.PINNED_KEY) ?: false
        val underLastUsedSection = item.header?.code?.equals(SourcePresenter.LAST_USED_KEY) ?: false
        val isPinned = item.isPinned ?: underPinnedSection
        val showLanguage = source.includeLangInName(adapter.enabledLanguages, adapter.extensionManager)
        val sourceName = if (showLanguage && (underPinnedSection || underLastUsedSection)) source.toString() else source.name
        binding.title.text = sourceName

        binding.sourcePin.apply {
            imageTintList = ColorStateList.valueOf(
                context.getResourceColor(
                    if (isPinned) {
                        R.attr.colorSecondary
                    } else {
                        AR.attr.textColorSecondary
                    },
                ),
            )
            compatToolTipText = context.getString(if (isPinned) MR.strings.unpin else MR.strings.pin)
            setImageResource(
                if (isPinned) {
                    R.drawable.ic_pin_24dp
                } else {
                    R.drawable.ic_pin_outline_24dp
                },
            )
        }

        // Set source icon after layout. Loading Coil requests during bind can throw if the
        // row is recycled mid-layout, so run it later and never let one bad icon crash the list.
        binding.sourceImage.dispose()
        binding.sourceImage.setImageResource(R.drawable.ic_language_24dp)
        itemView.post {
            runCatching {
                val icon = source.icon()
                when {
                    icon != null -> binding.sourceImage.setImageDrawable(icon)
                    item.source.id == LocalSource.ID -> binding.sourceImage.setImageResource(R.mipmap.ic_local_source)
                    else -> {
                        // One icon pipeline for all sources: try the site favicon, fall back to
                        // the generic language icon if it cannot be loaded.
                        val base = ((source as? HttpSource)?.baseUrl ?: "").trimEnd('/')
                        val faviconUrl = if (base.isBlank()) null else "$base/favicon.ico"
                        if (faviconUrl != null) {
                            binding.sourceImage.load(faviconUrl) {
                                error(R.drawable.ic_language_24dp)
                            }
                        } else {
                            binding.sourceImage.setImageResource(R.drawable.ic_language_24dp)
                        }
                    }
                }
            }
        }

        binding.sourceLatest.isVisible = source.supportsLatest
    }

    override fun getFrontView(): View {
        return binding.card
    }

    override fun getRearStartView(): View {
        return binding.startView
    }

    override fun getRearEndView(): View {
        return binding.endView
    }
}
