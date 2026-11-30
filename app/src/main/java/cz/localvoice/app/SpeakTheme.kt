package cz.localvoice.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

// Container roles are set explicitly. The Material defaults are lavender and clash with the palette.
private val LightColors = lightColorScheme(
    primary = Color(0xFF245BDB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2EBFF),
    onPrimaryContainer = Color(0xFF16243C),
    secondary = Color(0xFF14735A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2EBFF),
    onSecondaryContainer = Color(0xFF16243C),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF16243C),
    surface = Color.White,
    onSurface = Color(0xFF16243C),
    surfaceVariant = Color(0xFFE8EDF5),
    onSurfaceVariant = Color(0xFF46556D),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE8EDF5),
    outline = Color(0xFF6D7B90),
    outlineVariant = Color(0xFFC9D2E0),
    error = Color(0xFFB3261E),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFADC6FF),
    onPrimary = Color(0xFF102C70),
    primaryContainer = Color(0xFF233D70),
    onPrimaryContainer = Color(0xFFE2EBFF),
    secondary = Color(0xFF82D7B5),
    onSecondary = Color(0xFF0B3828),
    secondaryContainer = Color(0xFF233D70),
    onSecondaryContainer = Color(0xFFE2EBFF),
    background = Color(0xFF0F192B),
    onBackground = Color(0xFFEEF3FC),
    surface = Color(0xFF16243C),
    onSurface = Color(0xFFEEF3FC),
    surfaceVariant = Color(0xFF27364D),
    onSurfaceVariant = Color(0xFFC0CBDD),
    surfaceContainerLowest = Color(0xFF0F192B),
    surfaceContainerLow = Color(0xFF16243C),
    surfaceContainer = Color(0xFF16243C),
    surfaceContainerHigh = Color(0xFF1F2E47),
    surfaceContainerHighest = Color(0xFF27364D),
    outline = Color(0xFF929FB3),
    outlineVariant = Color(0xFF3A4A63),
    error = Color(0xFFFFB4AB),
)

enum class AppThemeMode {
    SYSTEM, LIGHT, DARK;

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

@Composable
fun SpeakTheme(mode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val typography = Typography()
    MaterialTheme(
        colorScheme = if (mode.isDark(isSystemInDarkTheme())) DarkColors else LightColors,
        typography = typography.copy(
            headlineLarge = typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
            headlineMedium = typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
            headlineSmall = typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            titleLarge = typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            labelSmall = typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        ),
        content = content,
    )
}
