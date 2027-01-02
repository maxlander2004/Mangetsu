package eu.kanade.tachiyomi.ui.base

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * Presentation-only surface tiers for the Liquid Glass look.
 *
 * These values are intentionally kept as a small, reusable helper so layouts and
 * Compose code can share the same tier names without changing any data flow.
 */
enum class GlassSurface {
    Chrome,
    Card,
    Accent,
}

/**
 * Applies a real hardware blur when the device supports it. On older devices this
 * is a no-op and callers should keep a translucent tinted background.
 */
fun View.applyGlassBlur(radius: Float = 20f) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    try {
        setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
    } catch (ignored: Throwable) {
        // Fall back to the tinted translucent surface.
    }
}
