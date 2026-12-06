package com.adskipper.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF006C4C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF9CF2C8),
    onPrimaryContainer = Color(0xFF00210F),
    secondary = Color(0xFF4D6357),
    tertiary = Color(0xFF3D6373),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF80D5A8),
    onPrimary = Color(0xFF00391F),
    primaryContainer = Color(0xFF005232),
    onPrimaryContainer = Color(0xFF9CF2C8),
    secondary = Color(0xFFB5CCBD),
    tertiary = Color(0xFFA5CDDE),
)

@Composable
fun AdSkipperTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
