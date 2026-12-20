package app.easymusic.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal val LightColorScheme = lightColorScheme(
    primary = Color(0xFF007A50),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE2E5),
    onPrimaryContainer = Color(0xFF171717),
    secondary = Color(0xFF55595B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE2E5),
    onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF55595B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDDE2E5),
    onTertiaryContainer = Color.Black,
    background = Color(0xFFF5F7F9),
    onBackground = Color(0xFF171717),
    surface = Color.White,
    onSurface = Color(0xFF171717),
    surfaceTint = Color(0xFF007A50),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF5F7F9),
    surfaceContainer = Color(0xFFF0F2F4),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE7EAED),
    surfaceVariant = Color(0xFFE7EAED),
    onSurfaceVariant = Color(0xFF55595B),
    outline = Color(0xFF74787B),
    outlineVariant = Color(0xFFC9CED2),
    inverseSurface = Color(0xFF202223),
    inverseOnSurface = Color(0xFFF5F7F9),
    inversePrimary = Color(0xFF65E7AB),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFDECEA),
    onErrorContainer = Color(0xFF7F1D1D),
)

internal val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF65E7AB),
    onPrimary = Color(0xFF003824),
    primaryContainer = Color(0xFF434649),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFC5C9CB),
    onSecondary = Color(0xFF151718),
    secondaryContainer = Color(0xFF434649),
    onSecondaryContainer = Color.White,
    tertiary = Color(0xFFC5C9CB),
    onTertiary = Color(0xFF151718),
    tertiaryContainer = Color(0xFF434649),
    onTertiaryContainer = Color.White,
    background = Color(0xFF151718),
    onBackground = Color(0xFFF5F7F9),
    surface = Color(0xFF202223),
    onSurface = Color(0xFFF5F7F9),
    surfaceTint = Color(0xFF65E7AB),
    surfaceContainerLowest = Color(0xFF101213),
    surfaceContainerLow = Color(0xFF151718),
    surfaceContainer = Color(0xFF202223),
    surfaceContainerHigh = Color(0xFF272A2D),
    surfaceContainerHighest = Color(0xFF363A3C),
    surfaceVariant = Color(0xFF363A3C),
    onSurfaceVariant = Color(0xFFC5C9CB),
    outline = Color(0xFF7B8185),
    outlineVariant = Color(0xFF3D4245),
    inverseSurface = Color.White,
    inverseOnSurface = Color(0xFF171717),
    inversePrimary = Color(0xFF007A50),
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
