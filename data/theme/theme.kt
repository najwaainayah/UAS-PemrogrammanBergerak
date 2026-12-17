package com.example.todoceria.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val White = Color(0xFFFFFFFF)
    val Peach = Color(0xFFF4D6BC)
    val PeachSoft = Color(0xFFFDF3EA)
    val Red = Color(0xFFE24B2C)
    val Blue = Color(0xFF306CB8)
    val Orange = Color(0xFFE97C2D)
    val Green = Color(0xFF40A747)
    val Ink = Color(0xFF2B1B12)
}

private val LightColors = lightColorScheme(
    primary = Palette.Orange,
    onPrimary = Color.White,
    secondary = Palette.Blue,
    onSecondary = Color.White,
    tertiary = Palette.Green,
    background = Palette.White,
    onBackground = Palette.Ink,
    surface = Palette.White,
    onSurface = Palette.Ink,
    surfaceVariant = Palette.Peach,
    error = Palette.Red,
    onError = Color.White
)

@Composable
fun TodoCeriaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = Typography(),
        content = content
    )
}
