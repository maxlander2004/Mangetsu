package eu.kanade.tachiyomi.data.coil

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import eu.kanade.tachiyomi.data.cover.CoverTileText

/**
 * Neutral tile shown only when a title has no usable cover at all.
 * It shows the full title wrapped on up to 4 lines, never initials or one letter.
 */
class CoverPlaceholderDrawable(
    private val title: String?,
) : Drawable() {

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFBDBDBD")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF424242")
        textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val radius = minOf(bounds.width(), bounds.height()) * 0.08f
        canvas.drawRoundRect(RectF(bounds), radius, radius, backgroundPaint)

        val lines = if (title.isNullOrBlank()) emptyList() else CoverTileText.lines(title, maxChars = maxOf(8, bounds.width() / 24), maxLines = 4)
        val maxTextWidth = bounds.width() * 0.86f
        var textSize = bounds.height() * (if (lines.size <= 2) 0.12f else 0.09f)
        textPaint.textSize = textSize
        while (textSize > 8f && lines.any { textPaint.measureText(it) > maxTextWidth }) {
            textSize *= 0.9f
            textPaint.textSize = textSize
        }
        val lineHeight = textPaint.fontSpacing * 1.08f
        if (lines.isNotEmpty()) {
            val totalHeight = lineHeight * lines.size
            var y = bounds.exactCenterY() - totalHeight / 2f + lineHeight * 0.8f
            val x = bounds.exactCenterX()
            for (line in lines) {
                canvas.drawText(line, x, y, textPaint)
                y += lineHeight
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        backgroundPaint.alpha = alpha
        textPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        backgroundPaint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
