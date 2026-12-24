package ir.rahgozar.vpn.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Neon palette: deep navy shells, mint accents, violet glow. */
val Neon = Color(0xFF2EE6A8)
val NeonSoft = Color(0xFF6FF5CE)
val Violet = Color(0xFF7A5CFF)
val SkyBlue = Color(0xFF39C6FF)
val Danger = Color(0xFFFF4D5E)
val DeepBackground = Color(0xFF04090F)
val CardSurface = Color(0xFF0A1520)
val CardSurfaceAlt = Color(0xFF102132)

private val RahgozarColors = darkColorScheme(
    primary = Neon,
    onPrimary = Color(0xFF031F17),
    primaryContainer = Color(0xFF10493B),
    onPrimaryContainer = Color(0xFFB8F7E4),
    secondary = SkyBlue,
    onSecondary = Color(0xFF031C29),
    background = DeepBackground,
    onBackground = Color(0xFFE9F6F2),
    surface = CardSurface,
    onSurface = Color(0xFFE9F6F2),
    surfaceVariant = CardSurfaceAlt,
    onSurfaceVariant = Color(0xFFA9BFCE),
    outline = Color(0xFF27404F),
    error = Danger,
    onError = Color(0xFF2A0509),
)

@Composable
fun RahgozarTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RahgozarColors,
        typography = Typography(),
        content = content,
    )
}
