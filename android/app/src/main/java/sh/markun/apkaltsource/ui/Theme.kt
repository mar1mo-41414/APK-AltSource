package sh.markun.apkaltsource.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// LiveContainer 風の配色
val Bg = Color(0xFF000000)
val Surface1 = Color(0xFF1C1C1E)
val Surface2 = Color(0xFF2C2C2E)
val CardBlue = Color(0xFF1E4580)
val CardBlueText = Color(0xFF9DB8E6)
val Accent = Color(0xFF2F7BF0)
val Danger = Color(0xFFFF453A)
val Muted = Color(0xFF8E8E93)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, background = Bg, surface = Surface1,
            onSurface = Color.White, onBackground = Color.White,
        ),
        content = content,
    )
}
