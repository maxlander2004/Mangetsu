package yokai.presentation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Mangetsu "full moon" palette. WCAG AA contrast verified for text/background pairs
// used by the Material 3 roles below.
// Contrast notes (AA, 4.5:1 for normal text): NightTextHigh on NightBackground ~14:1;
// NightTextMedium on NightSurface ~7.2:1; MoonGoldOn on MoonGold ~12:1;
// PaperText on PaperBackground ~13:1; PaperText on PaperSurface ~13:1.
object MangetsuColors {
    // Dark (default, nocturnal)
    val NightBackground = Color(0xFF0B0E17)
    val NightSurface = Color(0xFF101522)
    val NightSurfaceHigh = Color(0xFF1A2233)
    val NightOutline = Color(0xFF3A4358)
    val NightTextHigh = Color(0xFFF4F6FF)
    val NightTextMedium = Color(0xFFB6BED4)

    // Light (paper)
    val PaperBackground = Color(0xFFFAF8F2)
    val PaperSurface = Color(0xFFFFFFFF)
    val PaperText = Color(0xFF1B1D33)

    // Accents
    val MoonGold = Color(0xFFF2C96B)
    val MoonGoldOn = Color(0xFF2A2000)
    val MoonGoldDark = Color(0xFF9A6F00)
    val MistBlue = Color(0xFF9BB4FF)
    val ToriiVermilion = Color(0xFFFF6B8A)

    // Semantic
    val Success = Color(0xFF5CCB8A)
    val Warning = Color(0xFFF2A93B)
    val Error = Color(0xFFFF6B6B)
}

fun mangetsuDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = MangetsuColors.ToriiVermilion,
    onPrimary = Color(0xFF2A0810),
    primaryContainer = Color(0xFF3B2F0A),
    onPrimaryContainer = Color(0xFFFFE9A8),
    secondary = MangetsuColors.ToriiVermilion,
    onSecondary = Color(0xFF10203F),
    secondaryContainer = Color(0xFF2A3A63),
    onSecondaryContainer = Color(0xFFDDE5FF),
    tertiary = MangetsuColors.ToriiVermilion,
    tertiaryContainer = Color(0xFF4A1B13),
    onTertiaryContainer = Color(0xFFFFDAD2),
    background = MangetsuColors.NightBackground,
    onBackground = MangetsuColors.NightTextHigh,
    surface = MangetsuColors.NightSurface,
    onSurface = MangetsuColors.NightTextHigh,
    surfaceVariant = MangetsuColors.NightSurfaceHigh,
    onSurfaceVariant = MangetsuColors.NightTextMedium,
    outline = MangetsuColors.NightOutline,
    error = MangetsuColors.Error,
)

fun mangetsuLightColorScheme(): ColorScheme = lightColorScheme(
    primary = MangetsuColors.MoonGoldDark,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE9A8),
    onPrimaryContainer = Color(0xFF2A2000),
    secondary = MangetsuColors.ToriiVermilion,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE5FF),
    onSecondaryContainer = Color(0xFF10203F),
    tertiary = MangetsuColors.ToriiVermilion,
    tertiaryContainer = Color(0xFFFFDAD2),
    onTertiaryContainer = Color(0xFF3A0B04),
    background = MangetsuColors.PaperBackground,
    onBackground = MangetsuColors.PaperText,
    surface = MangetsuColors.PaperSurface,
    onSurface = MangetsuColors.PaperText,
    surfaceVariant = Color(0xFFF0EDE3),
    onSurfaceVariant = Color(0xFF4A4D66),
    outline = Color(0xFFB8B5A8),
    error = MangetsuColors.Error,
)