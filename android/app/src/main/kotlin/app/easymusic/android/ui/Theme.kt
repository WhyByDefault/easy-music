package app.easymusic.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF007A50),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFFE6F4EE),
    onSecondaryContainer = Color(0xFF0B3B28),
    background = Color(0xFFF5F7F9),
    onBackground = Color(0xFF181B19),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF181B19),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEDF1F4),
    onSurfaceVariant = Color(0xFF4A534E),
    outline = Color(0xFF8A9490),
    outlineVariant = Color(0xFFDDE3E7),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFDECEA),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF65E7AB),
    onPrimary = Color(0xFF082016),
    secondaryContainer = Color(0xFF163327),
    onSecondaryContainer = Color(0xFFC7F5DF),
    background = Color(0xFF151718),
    onBackground = Color(0xFFECEFED),
    surface = Color(0xFF202223),
    onSurface = Color(0xFFECEFED),
    surfaceContainerHigh = Color(0xFF202223),
    surfaceVariant = Color(0xFF2B2E30),
    onSurfaceVariant = Color(0xFFB3BCB7),
    outline = Color(0xFF6E7773),
    outlineVariant = Color(0xFF33383A),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3E0B0B),
    errorContainer = Color(0xFF3B1B1B),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun EasyMusicTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        content = content,
    )
}
