package io.github.f0c.k10bleplus.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalDark = staticCompositionLocalOf { false }
val K10Blue:Color @Composable get() = MaterialTheme.colorScheme.primary
val K10Green:Color @Composable get() = MaterialTheme.colorScheme.secondary
val K10Orange:Color @Composable get() = MaterialTheme.colorScheme.tertiary
val K10Red:Color @Composable get() = MaterialTheme.colorScheme.error
val K10Purple:Color @Composable get() = if(LocalDark.current)Color(0xffd694ff) else Color(0xff7135aa)
val K10Teal:Color @Composable get() = if(LocalDark.current)Color(0xff64d2ff) else Color(0xff006778)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF71B6FF),
    onPrimary = Color(0xFF061C32),
    secondary = Color(0xff48da91),
    secondaryContainer = Color(0xff25476a),
    onSecondaryContainer = Color(0xffb6dcff),
    tertiary = Color(0xffffb455),
    error = Color(0xffff8b85),
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFF2F2F7),
    surface = Color(0xFF171D26),
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF212A36),
    onSurfaceVariant = Color(0xFF9AA7B8),
    outlineVariant = Color(0xFF2C3846)
)

private val LightColors = lightColorScheme(
    primary = Color(0xff105eac),
    onPrimary = Color.White,
    secondary = Color(0xff006942),
    tertiary = Color(0xff924400),
    error = Color(0xffb42320),
    secondaryContainer = Color(0xffdcecff),
    onSecondaryContainer = Color(0xff073e75),
    background = Color(0xfff2f5fa),
    onBackground = Color(0xFF171D26),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171D26),
    surfaceVariant = Color(0xffe6edf6),
    onSurfaceVariant = Color(0xff516179),
    outlineVariant = Color(0xffc3cfdf)
)

@Composable
fun K10BlePlusTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalDark provides darkTheme) {
        MaterialTheme(colorScheme = if(darkTheme) DarkColors else LightColors, content = content)
    }
}
