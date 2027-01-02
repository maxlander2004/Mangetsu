package eu.kanade.tachiyomi.ui.setting

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import eu.kanade.tachiyomi.R

/**
 * Draws one rounded glass card behind each contiguous group of setting rows.
 * Preference categories start a new card.
 */
class SettingsGlassCardDecoration(private val context: android.content.Context) :
    RecyclerView.ItemDecoration() {

    private val card: Drawable? = ContextCompat.getDrawable(context, R.drawable.bg_glass_card)

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val drawable = card ?: return
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val inset = 4f * context.resources.displayMetrics.density

        var start = -1
        fun drawRun(first: Int, last: Int) {
            val firstView = parent.findViewHolderForAdapterPosition(first)?.itemView ?: return
            val lastView = parent.findViewHolderForAdapterPosition(last)?.itemView ?: return
            val left = (parent.paddingLeft + inset).toInt()
            val right = (parent.width - parent.paddingRight - inset).toInt()
            val top = (firstView.top + inset).toInt()
            val bottom = (lastView.bottom - inset).toInt()
            if (bottom <= top) return
            drawable.setBounds(left, top, right, bottom)
            drawable.draw(c)
        }

        for (i in 0 until adapter.itemCount) {
            val pref = adapter.getItem(i)
            val row = pref != null && pref.isVisible && pref !is PreferenceCategory
            if (row && start == -1) {
                start = i
            } else if (!row && start != -1) {
                drawRun(start, i - 1)
                start = -1
            }
        }
        if (start != -1) drawRun(start, adapter.itemCount - 1)
    }

    override fun getItemOffsets(outRect: Rect, view: android.view.View, parent: RecyclerView, state: RecyclerView.State) {
        super.getItemOffsets(outRect, view, parent, state)
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val position = parent.getChildAdapterPosition(view)
        val pref = adapter.getItem(position)
        if (pref is PreferenceCategory) {
            outRect.top = (12f * context.resources.displayMetrics.density).toInt()
        }
    }
}
