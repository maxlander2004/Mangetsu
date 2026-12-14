package yokai.presentation.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object MangetsuShapes {
    val Card = RoundedCornerShape(20.dp)
    val Sheet = RoundedCornerShape(32.dp)
    val Dialog = RoundedCornerShape(30.dp)
    val Chip = RoundedCornerShape(50)
    val Button = RoundedCornerShape(50)
    val Cover = RoundedCornerShape(14.dp)
}

val MangetsuMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)