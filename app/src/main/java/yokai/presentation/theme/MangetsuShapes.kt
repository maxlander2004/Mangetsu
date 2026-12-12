package yokai.presentation.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object MangetsuShapes {
    val Card = RoundedCornerShape(16.dp)
    val Sheet = RoundedCornerShape(28.dp)
    val Dialog = RoundedCornerShape(28.dp)
    val Chip = RoundedCornerShape(50)
    val Button = RoundedCornerShape(50)
    val Cover = RoundedCornerShape(12.dp)
}

val MangetsuMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)