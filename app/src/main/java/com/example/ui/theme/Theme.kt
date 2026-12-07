package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode

private val KhabarnamaDarkColors = darkColorScheme(
    primary = RoyalBlue,
    onPrimary = CrispWhite,
    primaryContainer = RoyalBlueContainerDark,
    onPrimaryContainer = SkyBlue,
    secondary = SkyBlue,
    onSecondary = MidnightNavy,
    secondaryContainer = MidnightElevated,
    onSecondaryContainer = SlateTextLight,
    background = MidnightNavy,
    onBackground = CrispWhite,
    surface = MidnightSurface,
    onSurface = CrispWhite,
    surfaceVariant = MidnightCard,
    onSurfaceVariant = SlateMutedLight,
    outline = MidnightBorder,
    outlineVariant = MidnightElevated,
    error = CrimsonAccent,
    onError = CrispWhite
)

private val KhabarnamaLightColors = lightColorScheme(
    primary = RoyalBlue,
    onPrimary = CrispWhite,
    primaryContainer = RoyalBlueContainerLight,
    onPrimaryContainer = RoyalBluePressed,
    secondary = RoyalBluePressed,
    onSecondary = CrispWhite,
    secondaryContainer = DaylightCard,
    onSecondaryContainer = DaylightInk,
    background = DaylightBackground,
    onBackground = DaylightInk,
    surface = DaylightSurface,
    onSurface = DaylightInk,
    surfaceVariant = DaylightCard,
    onSurfaceVariant = DaylightMuted,
    outline = DaylightBorder,
    outlineVariant = DaylightBorder,
    error = CrimsonAccent,
    onError = CrispWhite
)

private val KhabarnamaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun KhabarnamaTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useDark) KhabarnamaDarkColors else KhabarnamaLightColors,
        typography = KhabarnamaTypography,
        shapes = KhabarnamaShapes,
        content = content
    )
}
