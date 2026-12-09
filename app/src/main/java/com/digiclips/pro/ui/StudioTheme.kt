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
    bg = Color(0xFF090D16),
    surface = Color(0xFF111827),
    surfaceElevated = Color(0xFF1E293B),
    border = Color(0xFF283548),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFF94A3B8),
    accent = Color(0xFF818CF8),
    accentSoft = Color(0xFF1E1B4B),
    success = Color(0xFF34D399),
    danger = Color(0xFFF87171)
)

val LightStudioPalette = StudioPalette(
    isDark = false,
    bg = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF1F5F9),
    border = Color(0xFFE2E8F0),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF64748B),
    accent = Color(0xFF4F46E5),
    accentSoft = Color(0xFFEDE9FE),
    success = Color(0xFF10B981),
    danger = Color(0xFFDC2626)
)

val LocalStudioColors = staticCompositionLocalOf { DarkStudioPalette }

object StudioTheme {
    val colors: StudioPalette
        @Composable get() = LocalStudioColors.current
}
