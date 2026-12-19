package com.walker.walkerinfo.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val darkScheme = darkColorScheme(
    primary = Color(0xFF03A9F4),
    secondary = Color(0xFF00BCD4),
    background = Color(0xFF111827),
    surface = Color(0xFF1F2937)
)

private val lightScheme = lightColorScheme(
    primary = Color(0xFF0369A1),
    secondary = Color(0xFF0E7490),
    background = Color(0xFFF4F8FB),
    surface = Color(0xFFFFFFFF)
)

@Composable
fun WalkerInfoTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkTheme) darkScheme else lightScheme, content = content)
}
