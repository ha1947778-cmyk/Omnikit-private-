package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = OmniPrimaryDark,
    onPrimary = OmniOnPrimaryDark,
    primaryContainer = OmniPrimaryContainerDark,
    onPrimaryContainer = OmniOnPrimaryContainerDark,
    secondary = OmniSecondaryDark,
    onSecondary = OmniOnSecondaryDark,
    secondaryContainer = OmniSecondaryContainerDark,
    onSecondaryContainer = OmniOnSecondaryContainerDark,
    tertiary = OmniTertiaryDark,
    onTertiary = OmniOnTertiaryDark,
    tertiaryContainer = OmniTertiaryContainerDark,
    onTertiaryContainer = OmniOnTertiaryContainerDark,
    background = OmniBackgroundDark,
    onBackground = OmniOnBackgroundDark,
    surface = OmniSurfaceDark,
    onSurface = OmniOnSurfaceDark,
    surfaceVariant = OmniSurfaceVariantDark,
    onSurfaceVariant = OmniOnSurfaceVariantDark,
    outline = OmniOutlineDark,
    outlineVariant = OmniOutlineVariantDark,
    error = OmniErrorDark
)

private val LightColorScheme = lightColorScheme(
    primary = OmniPrimaryLight,
    onPrimary = OmniOnPrimaryLight,
    primaryContainer = OmniPrimaryContainerLight,
    onPrimaryContainer = OmniOnPrimaryContainerLight,
    secondary = OmniSecondaryLight,
    onSecondary = OmniOnSecondaryLight,
    secondaryContainer = OmniSecondaryContainerLight,
    onSecondaryContainer = OmniOnSecondaryContainerLight,
    tertiary = OmniTertiaryLight,
    onTertiary = OmniOnTertiaryLight,
    tertiaryContainer = OmniTertiaryContainerLight,
    onTertiaryContainer = OmniOnTertiaryContainerLight,
    background = OmniBackgroundLight,
    onBackground = OmniOnBackgroundLight,
    surface = OmniSurfaceLight,
    onSurface = OmniOnSurfaceLight,
    surfaceVariant = OmniSurfaceVariantLight,
    onSurfaceVariant = OmniOnSurfaceVariantLight,
    outline = OmniOutlineLight,
    outlineVariant = OmniOutlineVariantLight,
    error = OmniErrorLight
)

val OmnikitShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun OmnikitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = OmnikitTypography,
        shapes = OmnikitShapes,
        content = content
    )
}
