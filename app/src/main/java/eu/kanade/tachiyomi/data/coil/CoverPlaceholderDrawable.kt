package eu.kanade.tachiyomi.data.coil

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.abs

class CoverPlaceholderDrawable(
    private val seed: String?,
) : Drawable() {

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    init {
        val color = colorFor(seed)
        backgroundPaint.color = color
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val radius = minOf(bounds.width(), bounds.height()) * 0.08f
        canvas.drawRoundRect(RectF(bounds), radius, radius, backgroundPaint)

        val letters = (seed?.trim()?.take(2)?.uppercase() ?: "?").ifBlank { "?" }
        textPaint.textSize = bounds.height() * 0.35f
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(letters, x, y, textPaint)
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

    private fun colorFor(seed: String?): Int {
        val hash = abs((seed ?: "").hashCode())
        val hue = (hash % 360).toFloat()
        return android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.75f))
    }
}