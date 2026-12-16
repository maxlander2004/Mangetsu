package eu.kanade.tachiyomi.data.coil

import android.view.View
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import coil3.Image
import coil3.target.ImageViewTarget
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.getResourceColor
import android.R as AR

class CoverViewTarget(
    view: ImageView,
    val progress: View? = null,
    val scaleType: ImageView.ScaleType = ImageView.ScaleType.CENTER_CROP,
    val title: String? = null,
) : ImageViewTarget(view) {

    override fun onError(error: Image?) {
        progress?.isVisible = false
        view.scaleType = ImageView.ScaleType.CENTER
        view.setImageDrawable(CoverPlaceholderDrawable(title))
    }

    override fun onStart(placeholder: Image?) {
        progress?.isVisible = true
        view.scaleType = scaleType
        view.setImageDrawable(CoverPlaceholderDrawable(title))
        super.onStart(placeholder)
    }

    override fun onSuccess(result: Image) {
        //val drawable = result?.asDrawable(view.context.resources)

        progress?.isVisible = false
        view.scaleType = scaleType
        super.onSuccess(result)
    }
}
