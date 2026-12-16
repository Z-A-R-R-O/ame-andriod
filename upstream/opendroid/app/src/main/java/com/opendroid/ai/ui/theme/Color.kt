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

// ── Dark palette: Soft obsidian ink & slate surfaces ─────────
val DarkPalette = OpenDroidColors(
    background = Color(0xFF09090B),      // Soft graphite ink
    surface = Color(0xFF121317),         // Elevated charcoal surface
    cardBackground = Color(0xFF181920),  // Soft neutral card surface
    elevatedSurface = Color(0xFF21232C), // Interactive / floating surface
    borderColor = Color(0x26FFFFFF),     // 15% crisp hairline divider
    textPrimary = Color(0xFFF5F5F7),     // Warm alabaster white
    textSecondary = Color(0xFFA1A7B5),   // High-contrast muted slate (>= 6.5:1)
    accentPrimary = Color(0xFF60A5FA),   // Calm sapphire-blue accent
    accentSoft = Color(0x1F60A5FA),      // Restrained sapphire tint
    accentNeonGreen = Color(0xFFF5F5F7), // Clean primary neutral accent for controls
    accentGreenButton = Color(0xFFF5F5F7),
    accentPurple = Color(0xFF818CF8),    // Soft indigo-iris
    accentCyan = Color(0xFF60A5FA),      // Unified calm sapphire
    accentRed = Color(0xFFF87171),       // Calm coral alert
    accentOrange = Color(0xFFFBBF24),    // Warm amber notice
    accentSuccess = Color(0xFF34D399),   // Calm emerald confirmation
    isDark = true
)

// ── Light palette: Warm alabaster & crisp paper surfaces ────
val LightPalette = OpenDroidColors(
    background = Color(0xFFFBFBFD),      // Apple-inspired soft off-white
    surface = Color(0xFFFFFFFF),         // Pure paper surface
    cardBackground = Color(0xFFFFFFFF),  // Elevated card white
    elevatedSurface = Color(0xFFF2F3F7), // Soft pebble fill
    borderColor = Color(0x1E0F172A),     // 12% ink hairline divider
    textPrimary = Color(0xFF0F172A),     // Deep slate ink
    textSecondary = Color(0xFF525A69),   // Accessible muted slate (>= 6.4:1)
    accentPrimary = Color(0xFF2563EB),   // Refined sapphire blue
    accentSoft = Color(0x142563EB),      // Soft sapphire wash
    accentNeonGreen = Color(0xFF0F172A), // Clean primary neutral ink
    accentGreenButton = Color(0xFF0F172A),
    accentPurple = Color(0xFF4F46E5),    // Soft indigo
    accentCyan = Color(0xFF2563EB),      // Unified refined sapphire
    accentRed = Color(0xFFDC2626),       // Crisp accessible red
    accentOrange = Color(0xFFD97706),    // Accessible amber
    accentSuccess = Color(0xFF059669),   // Accessible emerald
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

