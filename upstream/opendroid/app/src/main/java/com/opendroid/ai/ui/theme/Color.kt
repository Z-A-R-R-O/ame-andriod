package com.opendroid.ai.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/**
 * Ame / OpenDroid semantic color palette resolved via CompositionLocal so all screens
 * adapt cleanly between calm Light and Dark surfaces.
 */
data class OpenDroidColors(
    val background: Color,
    val surface: Color,
    val cardBackground: Color,
    val elevatedSurface: Color = cardBackground,
    val borderColor: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentPrimary: Color = Color(0xFF60A5FA),
    val accentSoft: Color = Color(0x1A60A5FA),
    val accentNeonGreen: Color,
    /** Primary high-contrast CTA fill. */
    val accentGreenButton: Color,
    val accentPurple: Color,
    val accentCyan: Color,
    val accentRed: Color,
    val accentOrange: Color = Color(0xFFF59E0B),
    val accentSuccess: Color = Color(0xFF34D399),
    val isDark: Boolean
)

// ── MONO 08 Dark palette: Obsidian monochrome surfaces ───────
val DarkPalette = OpenDroidColors(
    background = Color(0xFF090909),      // MONO 08 obsidian black
    surface = Color(0xFF111111),         // Elevated MONO panel surface
    cardBackground = Color(0xFF161616),  // Subtle charcoal surface
    elevatedSurface = Color(0xFF1D1D1D), // Interactive surface
    borderColor = Color(0x28FFFFFF),     // Crisp hairline divider
    textPrimary = Color(0xFFF1F1F1),     // Alabaster monochrome ink
    textSecondary = Color(0xFFA2A2A2),   // Accessible muted silver (>= 6.5:1)
    accentPrimary = Color(0xFFE8E8E8),   // Pure silver monochrome accent
    accentSoft = Color(0x1EE8E8E8),      // Restrained glow wash
    accentNeonGreen = Color(0xFFF1F1F1),
    accentGreenButton = Color(0xFFE9E9E9),
    accentPurple = Color(0xFFD4D4D4),    // Monochrome secondary tone
    accentCyan = Color(0xFFE8E8E8),
    accentRed = Color(0xFFF87171),       // Restrained safety stop highlight
    accentOrange = Color(0xFFFBBF24),
    accentSuccess = Color(0xFFD4D4D4),
    isDark = true
)

// ── MONO 08 Light palette: High-contrast paper monochrome ────
val LightPalette = OpenDroidColors(
    background = Color(0xFFF7F7F7),      // Crisp off-white canvas
    surface = Color(0xFFFFFFFF),         // Pure white panel
    cardBackground = Color(0xFFFFFFFF),
    elevatedSurface = Color(0xFFEDEDED), // Soft stone surface
    borderColor = Color(0x22090909),     // Crisp ink hairline
    textPrimary = Color(0xFF0F0F0F),     // Deep charcoal ink
    textSecondary = Color(0xFF525252),   // Accessible graphite ink
    accentPrimary = Color(0xFF111111),   // Monochrome charcoal accent
    accentSoft = Color(0x14111111),
    accentNeonGreen = Color(0xFF111111),
    accentGreenButton = Color(0xFF111111),
    accentPurple = Color(0xFF333333),
    accentCyan = Color(0xFF111111),
    accentRed = Color(0xFFDC2626),
    accentOrange = Color(0xFFD97706),
    accentSuccess = Color(0xFF111111),
    isDark = false
)

val LocalOpenDroidColors = compositionLocalOf { DarkPalette }

/** Access the active palette from any @Composable */
object AppTheme {
    val colors: OpenDroidColors
        @Composable
        @ReadOnlyComposable
        get() = LocalOpenDroidColors.current
}

// ── Dynamic Composable top-level aliases ────────────────────
// These allow all existing screens and composables to automatically
// adapt to Light / Dark theme dynamically without hardcoding DarkPalette!

val DarkBackground: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.background

val DarkSurface: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.surface

val CardBackground: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.cardBackground

val BorderColor: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.borderColor

val TextPrimary: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.textPrimary

val TextSecondary: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.textSecondary

val AccentNeonGreen: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentNeonGreen

val AccentGreenButton: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentGreenButton

val AccentPurple: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentPurple

val AccentCyan: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentCyan

val AccentRed: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentRed

val AccentOrange: Color
    @Composable
    @ReadOnlyComposable
    get() = AppTheme.colors.accentOrange

