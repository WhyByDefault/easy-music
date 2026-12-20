package app.easymusic.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal val LightColorScheme = lightColorScheme(
    primary = Color(0xFF245A43),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8D9),
    onPrimaryContainer = Color(0xFF1B261E),
    secondary = Color(0xFF535F55),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE8D9),
    onSecondaryContainer = Color(0xFF1B261E),
    tertiary = Color(0xFF535F55),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCE8D9),
    onTertiaryContainer = Color(0xFF1B261E),
    background = Color(0xFFF7F4EC),
    onBackground = Color(0xFF171717),
    surface = Color(0xFFFFFDF7),
    onSurface = Color(0xFF171717),
    surfaceTint = Color(0xFF245A43),
    surfaceContainerLowest = Color(0xFFFFFDF7),
    surfaceContainerLow = Color(0xFFF7F4EC),
    surfaceContainer = Color(0xFFF2EFE5),
    surfaceContainerHigh = Color(0xFFFFFDF7),
    surfaceContainerHighest = Color(0xFFEFEEE2),
    surfaceVariant = Color(0xFFEFEEE2),
    onSurfaceVariant = Color(0xFF535F55),
    outline = Color(0xFF747B71),
    outlineVariant = Color(0xFFC9CEC2),
    inverseSurface = Color(0xFF2B382F),
    inverseOnSurface = Color(0xFFF8F6EA),
    inversePrimary = Color(0xFFBCE2C5),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFDECEA),
    onErrorContainer = Color(0xFF7F1D1D),
)

internal val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFBCE2C5),
    onPrimary = Color(0xFF203828),
    primaryContainer = Color(0xFF354A3A),
    onPrimaryContainer = Color(0xFFF8F6EA),
    secondary = Color(0xFFC6D0C4),
    onSecondary = Color(0xFF203828),
    secondaryContainer = Color(0xFF354A3A),
    onSecondaryContainer = Color(0xFFF8F6EA),
    tertiary = Color(0xFFC6D0C4),
    onTertiary = Color(0xFF203828),
    tertiaryContainer = Color(0xFF354A3A),
    onTertiaryContainer = Color(0xFFF8F6EA),
    background = Color(0xFF202923),
    onBackground = Color(0xFFF8F6EA),
    surface = Color(0xFF2B382F),
    onSurface = Color(0xFFF8F6EA),
    surfaceTint = Color(0xFFBCE2C5),
    surfaceContainerLowest = Color(0xFF18221B),
    surfaceContainerLow = Color(0xFF202923),
    surfaceContainer = Color(0xFF2B382F),
    surfaceContainerHigh = Color(0xFF2B382F),
    surfaceContainerHighest = Color(0xFF354A3A),
    surfaceVariant = Color(0xFF354A3A),
    onSurfaceVariant = Color(0xFFC6D0C4),
    outline = Color(0xFF89988A),
    outlineVariant = Color(0xFF46574A),
    inverseSurface = Color(0xFFFFFDF7),
    inverseOnSurface = Color(0xFF171717),
    inversePrimary = Color(0xFF245A43),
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
