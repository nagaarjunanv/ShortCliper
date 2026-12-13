package com.digiclips.pro.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class StudioPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val accentSoft: Color,
    val success: Color,
    val danger: Color
)

val DarkStudioPalette = StudioPalette(
    isDark = true,
    bg = Color(0xFF0B0E13),
    surface = Color(0xFF151A22),
    surfaceElevated = Color(0xFF1B222D),
    border = Color(0xFF2B3441),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFF94A3B8),
    accent = Color(0xFF8AA8FF),
    accentSoft = Color(0xFF202D49),
    success = Color(0xFF34D399),
    danger = Color(0xFFF87171)
)

val LightStudioPalette = StudioPalette(
    isDark = false,
    bg = Color(0xFFF4F6F9),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEBEFF5),
    border = Color(0xFFE2E8F0),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF64748B),
    accent = Color(0xFF356AE6),
    accentSoft = Color(0xFFE5EDFF),
    success = Color(0xFF10B981),
    danger = Color(0xFFDC2626)
)

val LocalStudioColors = staticCompositionLocalOf { DarkStudioPalette }

object StudioTheme {
    val colors: StudioPalette
        @Composable get() = LocalStudioColors.current
}
