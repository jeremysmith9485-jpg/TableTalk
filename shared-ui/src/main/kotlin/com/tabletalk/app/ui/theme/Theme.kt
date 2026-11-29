package com.tabletalk.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class TableTonePalette(
    val pageBg: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val surfaceMuted: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentBlue: Color,
    val accentBlueHover: Color,
    val accentBlueTint: Color,
    val emeraldText: Color,
    val emeraldBg: Color,
    val amberText: Color,
    val amberBg: Color,
    val amberBorder: Color,
    val rosePrimary: Color,
    val roseBg: Color,
    val visualizerBg: Color,
    val visualizerBorder: Color,
    val curveCyan: Color,
)

val LightTableTonePalette = TableTonePalette(
    pageBg = Color(0xFFF8FAFC),
    cardBg = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFE2E8F0),
    surfaceMuted = Color(0xFFF1F5F9),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    accentBlue = Color(0xFF2563EB),
    accentBlueHover = Color(0xFF1D4ED8),
    accentBlueTint = Color(0xFFEFF6FF),
    emeraldText = Color(0xFF047857),
    emeraldBg = Color(0xFFECFDF5),
    amberText = Color(0xFF92400E),
    amberBg = Color(0xFFFFFBEB),
    amberBorder = Color(0xFFFDE68A),
    rosePrimary = Color(0xFFE11D48),
    roseBg = Color(0xFFFFF1F2),
    visualizerBg = Color(0xFF020617),
    visualizerBorder = Color(0xFF0F172A),
    curveCyan = Color(0xFF38BDF8),
)

val DarkTableTonePalette = TableTonePalette(
    pageBg = Color(0xFF090D16),
    cardBg = Color(0xFF111827),
    cardBorder = Color(0xFF1E293B),
    surfaceMuted = Color(0xFF1E293B),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFF94A3B8),
    accentBlue = Color(0xFF3B82F6),
    accentBlueHover = Color(0xFF2563EB),
    accentBlueTint = Color(0xFF172554),
    emeraldText = Color(0xFF34D399),
    emeraldBg = Color(0xFF064E3B),
    amberText = Color(0xFFFCD34D),
    amberBg = Color(0xFF451A03),
    amberBorder = Color(0xFF92400E),
    rosePrimary = Color(0xFFF43F5E),
    roseBg = Color(0xFF4C0519),
    visualizerBg = Color(0xFF020617),
    visualizerBorder = Color(0xFF1E293B),
    curveCyan = Color(0xFF38BDF8),
)

val LocalTableTonePalette = staticCompositionLocalOf { LightTableTonePalette }

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0F172A),
    onSecondary = Color.White,
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFE2E8F0),
    error = Color(0xFFE11D48),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF020617),
    background = Color(0xFF090D16),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF111827),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF1E293B),
    error = Color(0xFFF43F5E),
)

/**
 * TableTone Material 3 theme supporting Crisp Slate Light and Tabletop Dim Dark modes.
 */
@Composable
fun TableTalkTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkTableTonePalette else LightTableTonePalette
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    androidx.compose.runtime.CompositionLocalProvider(LocalTableTonePalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
