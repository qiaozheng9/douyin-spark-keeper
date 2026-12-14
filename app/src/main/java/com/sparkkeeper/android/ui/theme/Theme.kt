package com.sparkkeeper.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SparkPrimary = Color(0xFFC74724)
val SparkPrimaryDark = Color(0xFFAD391B)
val SparkAccent = Color(0xFFE97650)
val SparkPeachBg = Color(0xFFFFF4EE)
val SparkPeachBorder = Color(0xFFF6D4C4)
val SparkInk = Color(0xFF292C32)
val SparkMuted = Color(0xFF69707C)
val SparkPageBg = Color(0xFFF8F9FB)
val SparkCardBg = Color(0xFFFFFFFF)
val SparkDivider = Color(0xFFEBEEF3)
val SparkSuccess = Color(0xFF1E8E5A)
val SparkSuccessBg = Color(0xFFEAF7F0)
val SparkWarn = Color(0xFFC57B14)
val SparkWarnBg = Color(0xFFFFF6E6)
val SparkDanger = Color(0xFFC93838)
val SparkDangerBg = Color(0xFFFDEEEE)

private val SparkLightColors = lightColorScheme(
    primary = SparkPrimary,
    onPrimary = Color.White,
    primaryContainer = SparkPeachBg,
    onPrimaryContainer = Color(0xFF6A230F),
    secondary = SparkAccent,
    onSecondary = Color.White,
    background = SparkPageBg,
    onBackground = SparkInk,
    surface = SparkCardBg,
    onSurface = SparkInk,
    surfaceVariant = Color(0xFFF1F3F7),
    onSurfaceVariant = SparkMuted,
    outline = SparkDivider,
    error = SparkDanger,
)

@Composable
fun SparkKeeperTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SparkLightColors,
        content = content,
    )
}
