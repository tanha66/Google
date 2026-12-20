package ir.rahgozar.vpn.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val RahgozarColors = darkColorScheme(
    primary = Color(0xFF39D0A8),
    onPrimary = Color(0xFF03231B),
    primaryContainer = Color(0xFF124A3D),
    onPrimaryContainer = Color(0xFFC9F7E8),
    secondary = Color(0xFF8AC7F0),
    onSecondary = Color(0xFF06202F),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE7EEF4),
    surface = Color(0xFF131A22),
    onSurface = Color(0xFFE7EEF4),
    surfaceVariant = Color(0xFF1B2530),
    onSurfaceVariant = Color(0xFFB3C2CE),
    outline = Color(0xFF34424F),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0505),
)

@Composable
fun RahgozarTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RahgozarColors,
        typography = Typography(),
        content = content,
    )
}
