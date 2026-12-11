package com.aslan.mersal.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

/**
 * The "Dusk" color tokens (direction B, "Threads"): the single source of truth for the shared Compose
 * UI. Mirrored by hex in the share extension's Theme.swift; keep the two in step.
 *
 * Flat colors only, no gradients. [primary] is the teal that is safe for text and outlines on
 * [surface]; [action] is the bright teal that fills primary buttons, with [onAction] on it.
 * Your own messages sit in [bubbleOut]; the wide-window device list sits on [sidebar].
 */
@Immutable
data class MersalColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    /** Control borders. */
    val outline: Color,
    /** Hairlines between areas and around cards. */
    val divider: Color,
    val onBackground: Color,
    val muted: Color,
    val primary: Color,
    val onPrimary: Color,
    val action: Color,
    val onAction: Color,
    /** Sky blue, for links' file tiles. */
    val primaryEnd: Color,
    /** Amber, safe for text: new and unverified devices, warnings. */
    val accent: Color,
    /** Amber fill (the Pair button, unread counts), with [onAccentFill] on it. */
    val accentFill: Color,
    val onAccentFill: Color,
    val success: Color,
    val error: Color,
    val bubbleOut: Color,
    val onBubbleOut: Color,
    val mutedOnBubbleOut: Color,
    val linkOnBubbleOut: Color,
    val sidebar: Color,
    val onSidebar: Color,
    val mutedOnSidebar: Color,
    val sidebarSelected: Color,
    val isDark: Boolean,
)

val DuskDark = MersalColors(
    background = Color(0xFF0B1020),
    surface = Color(0xFF141B2E),
    surfaceElevated = Color(0xFF1C2540),
    outline = Color(0xFF2A3555),
    divider = Color(0xFF1F2A44),
    onBackground = Color(0xFFE6EAF5),
    muted = Color(0xFF8A94B2),
    primary = Color(0xFF2DD4BF),
    onPrimary = Color(0xFF04201C),
    action = Color(0xFF2DD4BF),
    onAction = Color(0xFF04201C),
    primaryEnd = Color(0xFF38BDF8),
    accent = Color(0xFFF59E0B),
    accentFill = Color(0xFFF59E0B),
    onAccentFill = Color(0xFF1A1203),
    success = Color(0xFF34D399),
    error = Color(0xFFF87171),
    bubbleOut = Color(0xFF134E4A),
    onBubbleOut = Color(0xFFE6FFFA),
    mutedOnBubbleOut = Color(0xFFA7D8D0),
    linkOnBubbleOut = Color(0xFF99F6E4),
    sidebar = Color(0xFF070B17),
    onSidebar = Color(0xFFE6EAF5),
    mutedOnSidebar = Color(0xFF94A3C4),
    sidebarSelected = Color(0xFF1C2540),
    isDark = true,
)

val DuskLight = MersalColors(
    background = Color(0xFFF5F7FB),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEEF2FA),
    outline = Color(0xFFD6DCEA),
    divider = Color(0xFFE3E8F2),
    onBackground = Color(0xFF0F172A),
    muted = Color(0xFF4B5675),
    primary = Color(0xFF0F766E),
    onPrimary = Color(0xFFFFFFFF),
    action = Color(0xFF2DD4BF),
    onAction = Color(0xFF04201C),
    primaryEnd = Color(0xFF0369A1),
    accent = Color(0xFFB45309),
    accentFill = Color(0xFFF59E0B),
    onAccentFill = Color(0xFF1A1203),
    success = Color(0xFF047857),
    error = Color(0xFFDC2626),
    bubbleOut = Color(0xFF0B1020),
    onBubbleOut = Color(0xFFE6EAF5),
    mutedOnBubbleOut = Color(0xFFA3AECB),
    linkOnBubbleOut = Color(0xFF5EEAD4),
    sidebar = Color(0xFF0B1020),
    onSidebar = Color(0xFFE6EAF5),
    mutedOnSidebar = Color(0xFF94A3C4),
    sidebarSelected = Color(0xFF1C2540),
    isDark = false,
)

/** The Dusk colors for [dark] or light. */
fun mersalColors(dark: Boolean): MersalColors = if (dark) DuskDark else DuskLight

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
            outlineVariant = divider,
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
            outlineVariant = divider,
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
