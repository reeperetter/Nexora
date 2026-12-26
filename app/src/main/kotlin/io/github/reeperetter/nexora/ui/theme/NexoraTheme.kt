package io.github.reeperetter.nexora.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.nexora.core.appearance.AppearanceSettings

private val LightColors = lightColorScheme(
    primary = Color(0xFF006684),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBDE9FF),
    onPrimaryContainer = Color(0xFF001F29),
    secondary = Color(0xFF4D616C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD0E6F3),
    onSecondaryContainer = Color(0xFF081E27),
    tertiary = Color(0xFF5F5A7D),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE5DEFF),
    onTertiaryContainer = Color(0xFF1B1736),
    background = Color(0xFFF5FAFD),
    onBackground = Color(0xFF171C1F),
    surface = Color(0xFFF5FAFD),
    onSurface = Color(0xFF171C1F),
    surfaceVariant = Color(0xFFDCE4E9),
    onSurfaceVariant = Color(0xFF40484C),
    outline = Color(0xFF70787D),
    outlineVariant = Color(0xFFC0C8CD),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF68D3FF),
    onPrimary = Color(0xFF003546),
    primaryContainer = Color(0xFF004D65),
    onPrimaryContainer = Color(0xFFBDE9FF),
    secondary = Color(0xFFB4CAD6),
    onSecondary = Color(0xFF1F333D),
    secondaryContainer = Color(0xFF354A54),
    onSecondaryContainer = Color(0xFFD0E6F3),
    tertiary = Color(0xFFC8C1EA),
    onTertiary = Color(0xFF312D4C),
    tertiaryContainer = Color(0xFF474364),
    onTertiaryContainer = Color(0xFFE5DEFF),
    background = Color(0xFF0F1417),
    onBackground = Color(0xFFDEE3E7),
    surface = Color(0xFF0F1417),
    onSurface = Color(0xFFDEE3E7),
    surfaceVariant = Color(0xFF40484C),
    onSurfaceVariant = Color(0xFFC0C8CD),
    outline = Color(0xFF8A9297),
    outlineVariant = Color(0xFF40484C),
)

/**
 * Тема застосунку: світла, темна або за системою, кольори з шпалер на Android 12+ і чорний фон для AMOLED
 * (розділ 12 ТЗ).
 */
@Composable
fun NexoraTheme(appearance: AppearanceSettings, content: @Composable () -> Unit) {
    val dark = appearance.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val base = when {
        appearance.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    val scheme = if (dark && appearance.amoledBlack) base.onPureBlack() else base
    MaterialTheme(colorScheme = scheme, content = content)
}

private fun ColorScheme.onPureBlack(): ColorScheme =
    copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black)
