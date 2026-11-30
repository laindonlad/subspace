package club.laindon.mesh.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Dark by default and dark by preference: a hub phone sits lit for days, and a grid-down evening
 * is not the time for a white screen.
 *
 * The container colours are all given, or Material fills them in from its own purple.
 */
private val Green = Color(0xFF1F6B49)
private val Mint = Color(0xFF7FE0B0)
private val Ink = Color(0xFF10171C)
private val Panel = Color(0xFF18222A)
private val Variant = Color(0xFF22313A)
private val Snow = Color(0xFFE8F1EC)
private val Paper = Color(0xFFF3F8F5)

private val dark = darkColorScheme(
    primary = Mint,
    onPrimary = Color(0xFF07140D),
    primaryContainer = Color(0xFF17412F),
    onPrimaryContainer = Mint,
    secondary = Color(0xFF6FD3E3),
    onSecondary = Color(0xFF04161A),
    secondaryContainer = Variant,
    onSecondaryContainer = Mint,
    // Warnings.
    tertiary = Color(0xFFFFC46B),
    onTertiary = Color(0xFF2A1B00),
    background = Ink,
    onBackground = Snow,
    surface = Ink,
    onSurface = Snow,
    surfaceVariant = Variant,
    onSurfaceVariant = Color(0xFF9FB3AA),
    surfaceContainerLowest = Ink,
    surfaceContainerLow = Panel,
    surfaceContainer = Panel,
    surfaceContainerHigh = Color(0xFF1E2A33),
    surfaceContainerHighest = Variant,
    outline = Color(0xFF5A6B66),
    outlineVariant = Color(0xFF26353E),
)

private val light = lightColorScheme(
    primary = Green,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCBEFDC),
    onPrimaryContainer = Color(0xFF07321F),
    secondary = Color(0xFF12707F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3EBE0),
    onSecondaryContainer = Color(0xFF0D3B29),
    tertiary = Color(0xFF8A5A00),
    onTertiary = Color.White,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE0EAE5),
    onSurfaceVariant = Color(0xFF4A5C55),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFE9F1ED),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE0EAE5),
    outline = Color(0xFF75867F),
    outlineVariant = Color(0xFFD5E0DA),
)

private val shapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
)

@Composable
fun SubspaceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) dark else light,
        shapes = shapes,
        content = content,
    )
}
