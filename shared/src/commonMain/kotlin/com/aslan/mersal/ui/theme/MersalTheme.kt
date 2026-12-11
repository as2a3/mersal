package com.aslan.mersal.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Spacing scale and layout constants. */
object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** Horizontal screen padding; [screenWide] on wide (desktop) windows. */
    val screen = 20.dp
    val screenWide = 24.dp

    /** Content is capped at this width and centered on wide windows. */
    val maxContentWidth = 720.dp

    /** At this window width and wider, the device list and the open thread sit side by side. */
    val twoPaneMinWidth = 840.dp

    /** The device list's width in the two-pane layout. */
    val sidebarWidth = 300.dp

    /** The Orbit and Calm homes' width in the two-pane layout. */
    val homePaneWidth = 400.dp

    /** A message bubble is at most this wide. */
    val bubbleMaxWidth = 460.dp
}

/** Corner radii. */
object Radii {
    val card = 20.dp
    val button = 14.dp
    val dialog = 28.dp
    val tile = 12.dp
    val bubble = 18.dp

    /** The bubble's corner nearest its sender. */
    val bubbleTail = 6.dp
}

object MersalShapes {
    val card = RoundedCornerShape(Radii.card)
    val button = RoundedCornerShape(Radii.button)
    val dialog = RoundedCornerShape(Radii.dialog)
    val tile = RoundedCornerShape(Radii.tile)
    val pill = RoundedCornerShape(percent = 50)

    /** A message from the other device: its tail at the bottom of the start side. */
    val bubbleIn = RoundedCornerShape(Radii.bubble, Radii.bubble, Radii.bubble, Radii.bubbleTail)

    /** A message from this device: its tail at the bottom of the end side. */
    val bubbleOut = RoundedCornerShape(Radii.bubble, Radii.bubble, Radii.bubbleTail, Radii.bubble)
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = MersalShapes.button,
    medium = MersalShapes.button,
    large = MersalShapes.card,
    extraLarge = MersalShapes.dialog,
)

private fun typography(): Typography {
    val base = Typography()
    fun TextStyle.heading(tracking: Double) = copy(fontWeight = FontWeight.SemiBold, letterSpacing = tracking.em)
    fun TextStyle.title() = copy(fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    fun TextStyle.label() = copy(fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp)
    return base.copy(
        displayLarge = base.displayLarge.heading(-0.02),
        displayMedium = base.displayMedium.heading(-0.02),
        displaySmall = base.displaySmall.heading(-0.015),
        headlineLarge = base.headlineLarge.heading(-0.015),
        headlineMedium = base.headlineMedium.heading(-0.01),
        headlineSmall = base.headlineSmall.heading(-0.01),
        titleLarge = base.titleLarge.title(),
        titleMedium = base.titleMedium.title(),
        titleSmall = base.titleSmall.title(),
        bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = base.bodySmall.copy(letterSpacing = 0.1.sp),
        labelLarge = base.labelLarge.label(),
        labelMedium = base.labelMedium.label(),
        labelSmall = base.labelSmall.label(),
    )
}

private val mersalTypography = typography()

/** Provides [MersalColors] for [dark] or light in [palette], and a matching Material3 theme. */
@Composable
fun MersalTheme(
    dark: Boolean = isSystemInDarkTheme(),
    palette: AccentPalette = AccentPalette.Teal,
    content: @Composable () -> Unit,
) {
    val colors = remember(dark, palette) { mersalColors(dark, palette) }
    CompositionLocalProvider(LocalMersalColors provides colors) {
        MaterialTheme(
            colorScheme = colors.toColorScheme(),
            typography = mersalTypography,
            shapes = shapes,
            content = content,
        )
    }
}

/** The current [MersalColors]. */
val mersalColors: MersalColors
    @Composable @ReadOnlyComposable get() = LocalMersalColors.current
