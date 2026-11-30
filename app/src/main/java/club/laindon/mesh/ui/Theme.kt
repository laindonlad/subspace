package club.laindon.mesh.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Dark by default and dark by preference: a hub phone sits lit for days, and a grid-down evening
 * is not the time for a white screen.
 */
private val Green = Color(0xFF2F7D58)
private val Mint = Color(0xFF7FE0B0)
private val Ink = Color(0xFF10171C)
private val Panel = Color(0xFF18222A)

private val dark = darkColorScheme(
    primary = Mint,
    onPrimary = Color(0xFF07140D),
    secondary = Green,
    background = Ink,
    onBackground = Color(0xFFE8F1EC),
    surface = Panel,
    onSurface = Color(0xFFE8F1EC),
    surfaceVariant = Color(0xFF22313A),
    onSurfaceVariant = Color(0xFF9FB3AA),
)

private val light = lightColorScheme(
    primary = Green,
    secondary = Mint,
)

@Composable
fun SubspaceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) dark else light,
        content = content,
    )
}
