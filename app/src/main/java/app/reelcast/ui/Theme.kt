package app.reelcast.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object RC {
    val Bg = Color(0xFF0F1115)
    val Surface = Color(0xFF171A21)
    val SurfaceHigh = Color(0xFF20242D)
    val Accent = Color(0xFFFF8A3D)
    val OnAccent = Color(0xFF1B1F27)
    val Text = Color(0xFFECEEF2)
    val TextDim = Color(0xFF9AA1AD)
    val Scrim = Color(0x99000000)
}

private val scheme = darkColorScheme(
    primary = RC.Accent,
    onPrimary = RC.OnAccent,
    secondary = RC.Accent,
    background = RC.Bg,
    onBackground = RC.Text,
    surface = RC.Surface,
    onSurface = RC.Text,
    surfaceVariant = RC.SurfaceHigh,
    onSurfaceVariant = RC.TextDim,
    surfaceContainer = RC.Surface,
    surfaceContainerHigh = RC.SurfaceHigh,
    surfaceContainerLow = RC.Surface,
)

@Composable
fun ReelcastTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
