package com.aslan.mersal.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

/**
 * The "Dusk" color tokens: the single source of truth for the shared Compose UI. Mirrored by hex
 * in the share extension's Theme.swift; keep the two in step.
 */
@Immutable
data class MersalColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val outline: Color,
    val onBackground: Color,
    val muted: Color,
    val primary: Color,
    val primaryEnd: Color,
    val onPrimary: Color,
    val accent: Color,
    val success: Color,
    val error: Color,
    val isDark: Boolean,
) {
    /** The brand gradient, teal to sky. */
    val brand: Brush get() = Brush.linearGradient(listOf(primary, primaryEnd))
}

val DuskDark = MersalColors(
    background = Color(0xFF0B1020),
    surface = Color(0xFF141B2E),
    surfaceElevated = Color(0xFF1C2540),
    outline = Color(0xFF2A3555),
    onBackground = Color(0xFFE6EAF5),
    muted = Color(0xFF8A94B2),
    primary = Color(0xFF2DD4BF),
    primaryEnd = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04201C),
    accent = Color(0xFFF59E0B),
    success = Color(0xFF34D399),
    error = Color(0xFFF87171),
    isDark = true,
)

val DuskLight = MersalColors(
    background = Color(0xFFF6F8FC),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEEF2FA),
    outline = Color(0xFFD6DCEA),
    onBackground = Color(0xFF0F172A),
    muted = Color(0xFF5B6683),
    primary = Color(0xFF0D9488),
    primaryEnd = Color(0xFF0284C7),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFD97706),
    success = Color(0xFF059669),
    error = Color(0xFFDC2626),
    isDark = false,
)

val LocalMersalColors = staticCompositionLocalOf { DuskDark }

/** Maps the tokens onto Material3 so stock components (dialogs, snackbars, fields, switches) inherit them. */
internal fun MersalColors.toColorScheme(): ColorScheme {
    val primaryContainer = primary.copy(alpha = 0.16f).compositeOver(surface)
    val errorContainer = error.copy(alpha = 0.16f).compositeOver(surface)
    val tertiaryContainer = accent.copy(alpha = 0.16f).compositeOver(surface)
    return if (isDark) {
        darkColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onBackground,
            inversePrimary = primaryEnd,
            secondary = primaryEnd,
            onSecondary = onPrimary,
            secondaryContainer = surfaceElevated,
            onSecondaryContainer = onBackground,
            tertiary = accent,
            onTertiary = onPrimary,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onBackground,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onBackground,
            surfaceVariant = surfaceElevated,
            onSurfaceVariant = muted,
            surfaceTint = primary,
            inverseSurface = onBackground,
            inverseOnSurface = background,
            error = error,
            onError = background,
            errorContainer = errorContainer,
            onErrorContainer = onBackground,
            outline = outline,
            outlineVariant = outline,
            scrim = Color.Black,
            surfaceBright = surfaceElevated,
            surfaceDim = background,
            surfaceContainerLowest = background,
            surfaceContainerLow = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = surfaceElevated,
            surfaceContainerHighest = surfaceElevated,
        )
    } else {
        lightColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onBackground,
            inversePrimary = primaryEnd,
            secondary = primaryEnd,
            onSecondary = onPrimary,
            secondaryContainer = surfaceElevated,
            onSecondaryContainer = onBackground,
            tertiary = accent,
            onTertiary = onPrimary,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onBackground,
            background = background,
            onBackground = onBackground,
            surface = surface,
            onSurface = onBackground,
            surfaceVariant = surfaceElevated,
            onSurfaceVariant = muted,
            surfaceTint = primary,
            inverseSurface = onBackground,
            inverseOnSurface = background,
            error = error,
            onError = surface,
            errorContainer = errorContainer,
            onErrorContainer = onBackground,
            outline = outline,
            outlineVariant = outline,
            scrim = Color.Black,
            surfaceBright = surface,
            surfaceDim = surfaceElevated,
            surfaceContainerLowest = surface,
            surfaceContainerLow = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = surface,
            surfaceContainerHighest = surfaceElevated,
        )
    }
}
