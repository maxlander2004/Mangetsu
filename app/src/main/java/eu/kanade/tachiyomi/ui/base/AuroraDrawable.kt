package eu.kanade.tachiyomi.ui.base

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Slowly drifting colour blobs behind the glass surfaces.
 *
 * Stays still on low-RAM devices, in battery saver and when system animations are off,
 * and schedules no frames while it is not visible.
 */
class AuroraDrawable(private val context: Context) : Drawable() {

    private class Blob(val color: Int, val x: Float, val y: Float, val radius: Float, val phase: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    }

    private val base = ContextCompat.getColor(context, R.color.background)
    private val blobs = listOf(
        Blob(ContextCompat.getColor(context, R.color.aurora_violet), 0.10f, 0.08f, 0.95f, 0.00f),
        Blob(ContextCompat.getColor(context, R.color.aurora_pink), 0.95f, 0.40f, 0.90f, 0.25f),
        Blob(ContextCompat.getColor(context, R.color.aurora_cyan), 0.00f, 0.68f, 0.80f, 0.50f),
        Blob(ContextCompat.getColor(context, R.color.aurora_amber), 0.90f, 0.96f, 0.75f, 0.75f),
    )
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val isLowRam =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    private val frame = Runnable { invalidateSelf() }

    private fun shouldAnimate() =
        !isLowRam && powerManager?.isPowerSaveMode != true && ValueAnimator.areAnimatorsEnabled()

    override fun onBoundsChange(bounds: Rect) {
        blobs.forEach {
            val radius = max(1f, bounds.width() * it.radius)
            it.paint.shader = RadialGradient(0f, 0f, radius, it.color, it.color and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        canvas.drawColor(base)
        val animate = shouldAnimate()
        val turn = if (animate) (SystemClock.uptimeMillis() % LOOP_MS) / LOOP_MS.toFloat() else 0f
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        blobs.forEach {
            val angle = (turn + it.phase) * 2f * PI.toFloat()
            val radius = width * it.radius
            canvas.save()
            canvas.translate(width * (it.x + 0.18f * cos(angle)), height * (it.y + 0.09f * sin(angle)))
            canvas.drawCircle(0f, 0f, radius, it.paint)
            canvas.restore()
        }
        unscheduleSelf(frame)
        if (animate && isVisible) scheduleSelf(frame, SystemClock.uptimeMillis() + FRAME_MS)
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) unscheduleSelf(frame) else if (changed) invalidateSelf()
        return changed
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    private companion object {
        const val LOOP_MS = 24_000L
        const val FRAME_MS = 50L
    }
}
