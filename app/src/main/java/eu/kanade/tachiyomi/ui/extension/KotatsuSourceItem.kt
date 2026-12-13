package eu.kanade.tachiyomi.ui.extension

import android.util.Log
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.davidea.flexibleadapter.items.AbstractSectionableItem
import eu.davidea.flexibleadapter.items.IFlexible
import eu.kanade.tachiyomi.R

/**
 * One row of the built-in Kotatsu source list shown in the Extensions tab.
 *
 * Every parser is always listed here, enabled or not, so the user can turn any of them on
 * or off. The same state controls which sources the Browse tab shows.
 */
class KotatsuSourceItem(
    val sourceId: Long,
    val name: String,
    val lang: String,
    val baseUrl: String?,
    val enabled: Boolean,
    header: ExtensionGroupItem? = null,
) : AbstractSectionableItem<KotatsuSourceHolder, ExtensionGroupItem>(header) {

    override fun getLayoutRes(): Int = R.layout.kotatsu_source_item

    override fun createViewHolder(
        view: View,
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
    ): KotatsuSourceHolder = KotatsuSourceHolder(view, adapter as ExtensionAdapter)

    override fun bindViewHolder(
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
        holder: KotatsuSourceHolder,
        position: Int,
        payloads: MutableList<Any?>?,
    ) {
        runCatching { holder.bind(this) }
            .onFailure { Log.e("KotatsuSourceItem", "Failed to bind source $sourceId", it) }
    }

    override fun equals(other: Any?): Boolean = (other as? KotatsuSourceItem)?.sourceId == sourceId

    override fun hashCode(): Int = sourceId.hashCode()
}
