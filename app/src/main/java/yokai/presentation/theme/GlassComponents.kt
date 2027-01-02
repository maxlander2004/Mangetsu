package yokai.presentation.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Rounded glass panel. Blur only on API 31+ and only for chrome/sheets, never tiles. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    glowCoral: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Color(0xB3101522)
    } else {
        Color(0xCC101522)
    }
    val rim = Color(0x3DFFFFFF)
    val coralGlow = if (glowCoral) Color(0x30FF6B8A) else Color.Transparent
    Box(
        modifier = modifier
            .shadow(elevation = 8.dp, shape = shape, ambientColor = Color(0x40000000))
            .background(fill, shape)
            .border(1.dp, Brush.verticalGradient(listOf(rim, Color(0x0FFFFFFF))), shape)
            .background(coralGlow, shape),
    ) {
        content()
    }
}

/** Large bold title with a white/pale-blue to coral-pink gradient and a faint coral glow. */
@Composable
fun GradientPageTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        style = TextStyle(
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            brush = Brush.horizontalGradient(
                listOf(Color(0xFFF4F6FF), Color(0xFFFF6B8A)),
            ),
            shadow = androidx.compose.ui.graphics.Shadow(
                color = Color(0x60FF6B8A),
                blurRadius = 12f,
            ),
        ),
    )
}

/** Small coral section label. */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        color = MangetsuColors.ToriiVermilion,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

/** Round glass icon button. */
@Composable
fun RoundGlassButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .background(Color(0xB3101522), CircleShape)
            .border(1.dp, Color(0x3DFFFFFF), CircleShape)
            .shadow(4.dp, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.IconButton(onClick = onClick) {
            Icon(icon, contentDescription = contentDescription, tint = Color(0xFFF4F6FF))
        }
    }
}

/** Coral gradient switch. */
@Composable
fun CoralSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = MangetsuColors.ToriiVermilion,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = Color(0xFFB6BED4),
            uncheckedTrackColor = Color(0xFF3A4358),
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

/** Capsule header holding a title and trailing glass buttons, optional inline search. */
@Composable
fun GlassCapsuleHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
    searchField: @Composable (() -> Unit)? = null,
) {
    GlassSurface(modifier = modifier, cornerRadius = 24.dp) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GradientPageTitle(text = title)
            if (searchField != null) {
                Box(modifier = Modifier.weight(1f)) { searchField() }
            } else {
                Box(modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { trailing() }
        }
    }
}
