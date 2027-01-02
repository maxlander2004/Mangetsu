package eu.kanade.tachiyomi.ui.base

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlassBlurPolicyTest {

    @Test
    fun `blur is allowed on android 12 and newer on capable devices`() {
        assertTrue(GlassBlurPolicy.canUseBackdropBlur(sdkInt = 31, isLowRamDevice = false, isPowerSaveMode = false))
        assertTrue(GlassBlurPolicy.canUseBackdropBlur(sdkInt = 36, isLowRamDevice = false, isPowerSaveMode = false))
    }

    @Test
    fun `blur falls back on older android versions`() {
        assertFalse(GlassBlurPolicy.canUseBackdropBlur(sdkInt = 30, isLowRamDevice = false, isPowerSaveMode = false))
    }

    @Test
    fun `blur falls back on low ram devices and battery saver`() {
        assertFalse(GlassBlurPolicy.canUseBackdropBlur(sdkInt = 34, isLowRamDevice = true, isPowerSaveMode = false))
        assertFalse(GlassBlurPolicy.canUseBackdropBlur(sdkInt = 34, isLowRamDevice = false, isPowerSaveMode = true))
    }
}
