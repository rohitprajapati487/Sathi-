package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val SaathiDarkColorScheme = darkColorScheme(
    primary = TealSpark,
    onPrimary = OnTealSpark,
    primaryContainer = TealContainerDark,
    onPrimaryContainer = OnTealContainerDark,
    secondary = SaffronSpark,
    onSecondary = OnSaffronSpark,
    secondaryContainer = SaffronContainerDark,
    onSecondaryContainer = OnSaffronContainerDark,
    tertiary = CobaltAccent,
    onTertiary = OnCobaltDark,
    tertiaryContainer = CobaltContainerDark,
    onTertiaryContainer = OnCobaltContainerDark,
    background = ObsidianBg,
    onBackground = InkLight,
    surface = SlateSurface,
    onSurface = InkLight,
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = InkLightMuted,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = SlateSurfaceLow,
    surfaceContainer = SlateSurface,
    surfaceContainerHigh = SlateSurfaceHigh,
    surfaceContainerHighest = SlateSurfaceHighest,
    outline = SlateOutline,
    outlineVariant = SlateOutlineVariant,
    error = StatusErrorDark,
    onError = StatusErrorContainerDark,
    errorContainer = StatusErrorContainerDark,
    onErrorContainer = OnStatusErrorContainerDark
)

private val SaathiLightColorScheme = lightColorScheme(
    primary = TealDeep,
    onPrimary = OnTealDeep,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = OnTealContainerLight,
    secondary = AmberDeep,
    onSecondary = OnAmberDeep,
    secondaryContainer = AmberContainerLight,
    onSecondaryContainer = OnAmberContainerLight,
    tertiary = CobaltDeep,
    onTertiary = OnCobaltLight,
    tertiaryContainer = CobaltContainerLight,
    onTertiaryContainer = OnCobaltContainerLight,
    background = MistBg,
    onBackground = InkDark,
    surface = PureSurface,
    onSurface = InkDark,
    surfaceVariant = MistSurfaceHigh,
    onSurfaceVariant = InkDarkMuted,
    surfaceContainerLowest = PureSurface,
    surfaceContainerLow = MistSurfaceLow,
    surfaceContainer = PureSurface,
    surfaceContainerHigh = MistSurfaceHigh,
    surfaceContainerHighest = MistSurfaceHighest,
    outline = MistOutline,
    outlineVariant = MistOutlineVariant,
    error = StatusErrorLight,
    onError = PureSurface,
    errorContainer = StatusErrorContainerLight,
    onErrorContainer = OnStatusErrorContainerLight
)

val SaathiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SaathiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SaathiDarkColorScheme else SaathiLightColorScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = SaathiShapes,
        content = content
    )
}
