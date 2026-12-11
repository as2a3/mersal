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

/**
 * An accent palette's colors: [action] with [onAction] fills buttons on both themes; [textOnLight]
 * and [textOnDark] are its text-safe shades on each theme's surfaces; [linkOnNavy] is its links on
 * the light theme's navy bubbles; [bubbleDark] (with [onBubbleDark], [mutedOnBubbleDark],
 * [linkOnBubbleDark]) is this device's messages on the dark theme.
 */
@Immutable
data class PaletteColors(
    val action: Color,
    val onAction: Color,
    val textOnLight: Color,
    val textOnDark: Color,
    val linkOnNavy: Color,
    val bubbleDark: Color,
    val onBubbleDark: Color,
    val mutedOnBubbleDark: Color,
    val linkOnBubbleDark: Color,
)

val AccentPalette.colors: PaletteColors
    get() = when (this) {
        AccentPalette.Teal -> PaletteColors(
            action = Color(0xFF2DD4BF), onAction = Color(0xFF04201C),
            textOnLight = Color(0xFF0F766E), textOnDark = Color(0xFF2DD4BF), linkOnNavy = Color(0xFF5EEAD4),
            bubbleDark = Color(0xFF134E4A), onBubbleDark = Color(0xFFE6FFFA),
            mutedOnBubbleDark = Color(0xFFA7D8D0), linkOnBubbleDark = Color(0xFF99F6E4),
        )
        AccentPalette.Ocean -> PaletteColors(
            action = Color(0xFF38BDF8), onAction = Color(0xFF04223A),
            textOnLight = Color(0xFF0369A1), textOnDark = Color(0xFF38BDF8), linkOnNavy = Color(0xFF7DD3FC),
            bubbleDark = Color(0xFF0C4A6E), onBubbleDark = Color(0xFFE0F2FE),
            mutedOnBubbleDark = Color(0xFFA5CCE6), linkOnBubbleDark = Color(0xFFBAE6FD),
        )
        AccentPalette.Violet -> PaletteColors(
            action = Color(0xFFA78BFA), onAction = Color(0xFF1E1442),
            textOnLight = Color(0xFF6D28D9), textOnDark = Color(0xFFA78BFA), linkOnNavy = Color(0xFFC4B5FD),
            bubbleDark = Color(0xFF3B2A73), onBubbleDark = Color(0xFFF3EEFF),
            mutedOnBubbleDark = Color(0xFFC2B5EC), linkOnBubbleDark = Color(0xFFDDD6FE),
        )
        AccentPalette.Rose -> PaletteColors(
            action = Color(0xFFFB7185), onAction = Color(0xFF3B0712),
            textOnLight = Color(0xFFBE123C), textOnDark = Color(0xFFFB7185), linkOnNavy = Color(0xFFFDA4AF),
            bubbleDark = Color(0xFF6B1D2E), onBubbleDark = Color(0xFFFFF1F3),
            mutedOnBubbleDark = Color(0xFFF0B8C2), linkOnBubbleDark = Color(0xFFFECDD3),
        )
        AccentPalette.Lime -> PaletteColors(
            action = Color(0xFFA3E635), onAction = Color(0xFF1A2E05),
            textOnLight = Color(0xFF4D7C0F), textOnDark = Color(0xFFA3E635), linkOnNavy = Color(0xFFD9F99D),
            bubbleDark = Color(0xFF2F4A12), onBubbleDark = Color(0xFFF7FEE7),
            mutedOnBubbleDark = Color(0xFFC5DCA0), linkOnBubbleDark = Color(0xFFECFCCB),
        )
    }

/** The Dusk colors for [dark] or light, in [palette]'s accent. */
fun mersalColors(dark: Boolean, palette: AccentPalette): MersalColors {
    val p = palette.colors
    return if (dark) {
        DuskDark.copy(
            primary = p.textOnDark, onPrimary = p.onAction, action = p.action, onAction = p.onAction,
            bubbleOut = p.bubbleDark, onBubbleOut = p.onBubbleDark,
            mutedOnBubbleOut = p.mutedOnBubbleDark, linkOnBubbleOut = p.linkOnBubbleDark,
        )
    } else {
        DuskLight.copy(primary = p.textOnLight, action = p.action, onAction = p.onAction, linkOnBubbleOut = p.linkOnNavy)
    }
}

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
