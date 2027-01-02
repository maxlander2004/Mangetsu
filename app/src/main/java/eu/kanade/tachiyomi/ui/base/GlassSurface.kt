package eu.kanade.tachiyomi.ui.base

import android.app.ActivityManager
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.PowerManager
import android.view.View

/**
 * Presentation-only surface tiers for the Liquid Glass look.
 *
 * These values are intentionally kept as a small, reusable helper so layouts and
 * Compose code can share the same tier names without changing any data flow.
 */
enum class GlassSurface {
    /** Floating capsule navigation, headers, detached action buttons, reader HUD pills. */
    Chrome,

    /** Inset grouped settings cards, history cards, source tiles and category frames. */
    Card,

    /** Coral-tinted frosted pills, selected indicators, badges and active toggles. */
    Accent,
}

/**
 * Pure policy for real-time backdrop blur.
 *
 * Blur is only allowed on Android 12+ (RenderEffect), and never on low-RAM devices
 * or while battery saver is active. The app never applies blur to cover tiles or
 * scrolling content; those always use a translucent tinted surface.
 */
object GlassBlurPolicy {
    fun canUseBackdropBlur(
        sdkInt: Int = Build.VERSION.SDK_INT,
        isLowRamDevice: Boolean = false,
        isPowerSaveMode: Boolean = false,
    ): Boolean {
        return sdkInt >= Build.VERSION_CODES.S && !isLowRamDevice && !isPowerSaveMode
    }

    fun canUseBackdropBlur(context: Context): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return canUseBackdropBlur(
            sdkInt = Build.VERSION.SDK_INT,
            isLowRamDevice = activityManager?.isLowRamDevice == true,
            isPowerSaveMode = powerManager?.isPowerSaveMode == true,
        )
    }
}

/**
 * Applies a real hardware blur only when [GlassBlurPolicy] allows it. On older,
 * low-RAM and battery-saver devices this is a no-op so callers keep the
 * translucent tinted glass background. Only use this on static chrome views that
 * do not contain scrolling content, and clear it with [clearGlassBlur] when hidden.
 */
fun View.applyGlassBlur(radius: Float = 20f) {
    if (!GlassBlurPolicy.canUseBackdropBlur(context)) {
        clearGlassBlur()
        return
    }
    try {
        setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
    } catch (ignored: Throwable) {
        // Fall back to the tinted translucent surface.
        clearGlassBlur()
    }
}

fun View.clearGlassBlur() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            setRenderEffect(null)
        } catch (ignored: Throwable) {
            // Nothing to clear.
        }
    }
}
