package yokai.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.isSystemInDarkTheme

enum class MangetsuThemeVariant { Night, Paper }

val LocalMangetsuThemeVariant = staticCompositionLocalOf { MangetsuThemeVariant.Night }

@Composable
fun MangetsuTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (dark) mangetsuDarkColorScheme() else mangetsuLightColorScheme()
    MaterialTheme(
        colorScheme = colorScheme,
        shapes = MangetsuMaterialShapes,
        content = content,
    )
}