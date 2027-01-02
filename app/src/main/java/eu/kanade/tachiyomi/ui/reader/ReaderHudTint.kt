package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap

/**
 * Adaptive liquid-glass tint for the reader HUD.
 *
 * The tint is intentionally a small pure value so it can be computed off the main
 * thread from a sampled page region and unit-tested without Android views.
 * Both variants keep white text readable: bright pages get a darker, more opaque
 * glass, while dark spreads get a slightly lighter slate glass.
 */
data class ReaderHudTint(
    val fillColor: Int,
    val strokeColor: Int,
    val isBrightPage: Boolean,
)

object ReaderHudTintResolver {
    /** Average sRGB luminance (0..1) above which the underlying page counts as bright. */
    const val BRIGHT_LUMINANCE_THRESHOLD = 0.58f

    fun resolve(averageLuminance: Float): ReaderHudTint {
        val lum = averageLuminance.coerceIn(0f, 1f)
        return if (lum >= BRIGHT_LUMINANCE_THRESHOLD) {
            ReaderHudTint(
                fillColor = 0xE60B0E17.toInt(),
                strokeColor = 0x47FFFFFF,
                isBrightPage = true,
            )
        } else {
            ReaderHudTint(
                fillColor = 0xC2101522.toInt(),
                strokeColor = 0x3DFFFFFF,
                isBrightPage = false,
            )
        }
    }

    /** Computes average luminance from sampled ARGB pixels. Safe to call off the main thread. */
    fun averageLuminance(bitmap: Bitmap): Float {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return 0f
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        if (pixels.isEmpty()) return 0f
        var sum = 0.0
        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            sum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
        }
        return (sum / pixels.size).toFloat()
    }
}
