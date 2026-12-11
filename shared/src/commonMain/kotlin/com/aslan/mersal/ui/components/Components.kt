package com.aslan.mersal.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

/** Centers the content, capped at [Spacing.maxContentWidth], with wider padding on wide windows. */
@Composable
fun ScreenContainer(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val horizontal = if (maxWidth >= 840.dp) Spacing.screenWide else Spacing.screen
        Column(
            Modifier.widthIn(max = Spacing.maxContentWidth + horizontal * 2)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = horizontal),
            content = content,
        )
    }
}

/** Surface card: 20dp radius, hairline outline, no heavy shadow. */
@Composable
fun MersalCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(Spacing.lg),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = mersalColors
    Column(
        modifier
            .clip(MersalShapes.card)
            .background(colors.surface)
            .border(1.dp, colors.divider, MersalShapes.card)
            .padding(padding),
        content = content,
    )
}

/** A section title with an optional trailing count. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, count: Int? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = Spacing.sm, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = mersalColors.onBackground)
        if (count != null && count > 0) {
            Text(
                count.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = mersalColors.muted,
                modifier = Modifier
                    .clip(MersalShapes.pill)
                    .background(mersalColors.surfaceElevated)
                    .padding(horizontal = Spacing.sm, vertical = 2.dp),
            )
        }
    }
}

/** Primary action: filled with [MersalColors.action]. */
@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = mersalColors
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = MersalShapes.button,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.action,
            contentColor = colors.onAction,
            disabledContainerColor = colors.outline,
            disabledContentColor = colors.muted,
        ),
        contentPadding = PaddingValues(horizontal = Spacing.lg + Spacing.xs, vertical = 10.dp),
        modifier = modifier.heightIn(min = 44.dp),
        content = content,
    )
}

/** Secondary action: tinted with the primary color. */
@Composable
fun TonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = mersalColors.primary,
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = MersalShapes.button,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = tint.copy(alpha = 0.14f),
            contentColor = tint,
        ),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = 10.dp),
        modifier = modifier.heightIn(min = 44.dp),
        content = content,
    )
}

/** Quiet action: hairline outline, muted text. */
@Composable
fun QuietButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = mersalColors
    OutlinedButton(
        onClick = onClick,
        shape = MersalShapes.button,
        border = BorderStroke(1.dp, colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.muted),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = 10.dp),
        modifier = modifier.heightIn(min = 44.dp),
        content = content,
    )
}

enum class Glyph { Desktop, Phone }

fun glyphFor(platform: String): Glyph = when (platform.lowercase()) {
    "android", "ios" -> Glyph.Phone
    else -> Glyph.Desktop
}

/**
 * A rounded square with a platform glyph (a desktop when [platform] is unknown) and, when [online]
 * is set, a dot in the corner: green when reachable, grey when not. [onSidebar] uses the sidebar's
 * colors.
 */
@Composable
fun DeviceAvatar(
    platform: String?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    online: Boolean? = null,
    onSidebar: Boolean = false,
) {
    val colors = mersalColors
    val plate = if (onSidebar) colors.sidebarSelected else if (colors.isDark) colors.surfaceElevated else colors.sidebar
    Box(modifier.size(size)) {
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(size * 0.32f)).background(plate),
            contentAlignment = Alignment.Center,
        ) {
            PlatformGlyph(glyphFor(platform.orEmpty()), Modifier.size(size * 0.5f), colors.action)
        }
        if (online != null) {
            val ring = if (onSidebar) colors.sidebar else colors.surface
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(12.dp)
                    .clip(MersalShapes.pill)
                    .background(ring)
                    .padding(2.dp)
                    .clip(MersalShapes.pill)
                    .background(if (online) colors.success else colors.muted),
            )
        }
    }
}

@Composable
fun PlatformGlyph(glyph: Glyph, modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        when (glyph) {
            Glyph.Desktop -> {
                val screenTop = h * 0.14f
                val screenH = h * 0.56f
                drawRoundRect(
                    color,
                    topLeft = Offset(w * 0.06f, screenTop),
                    size = Size(w * 0.88f, screenH),
                    cornerRadius = CornerRadius(w * 0.08f),
                    style = Stroke(stroke),
                )
                drawLine(color, Offset(w * 0.5f, screenTop + screenH), Offset(w * 0.5f, h * 0.84f), stroke)
                drawLine(color, Offset(w * 0.3f, h * 0.86f), Offset(w * 0.7f, h * 0.86f), stroke, StrokeCap.Round)
            }
            Glyph.Phone -> {
                drawRoundRect(
                    color,
                    topLeft = Offset(w * 0.26f, h * 0.06f),
                    size = Size(w * 0.48f, h * 0.88f),
                    cornerRadius = CornerRadius(w * 0.12f),
                    style = Stroke(stroke),
                )
                drawLine(color, Offset(w * 0.42f, h * 0.8f), Offset(w * 0.58f, h * 0.8f), stroke, StrokeCap.Round)
            }
        }
    }
}

/** A pill with a dot, tinted by [tint]. */
@Composable
fun StatusBadge(text: String, tint: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(MersalShapes.pill)
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).clip(MersalShapes.pill).background(tint))
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

/** Subtle concentric rings in the primary color, expanding on a 2.4s cycle. */
@Composable
fun RadarPulse(modifier: Modifier = Modifier, size: Dp = 120.dp) {
    val colors = mersalColors
    val transition = rememberInfiniteTransition()
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
    )
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val maxRadius = this.size.minDimension / 2f
            for (i in 0 until 3) {
                val t = (phase + i / 3f) % 1f
                val radius = maxRadius * (0.25f + 0.75f * t)
                drawCircle(colors.primary, radius = radius, alpha = (1f - t) * 0.55f, style = Stroke(1.5.dp.toPx()))
            }
            drawCircle(colors.primary, radius = maxRadius * 0.22f, alpha = 0.18f)
        }
        Box(Modifier.size(size * 0.2f).clip(MersalShapes.pill).background(colors.action))
    }
}

/** Rounded progress bar in [fill] on [track]; [progress] null shows an indeterminate sweep. */
@Composable
fun ProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
    fill: Color = mersalColors.action,
    track: Color = mersalColors.surfaceElevated,
) {
    val animated by animateFloatAsState((progress ?: 0f).coerceIn(0f, 1f), tween(300))
    val sweep = if (progress == null) {
        val transition = rememberInfiniteTransition()
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        ).value
    } else {
        0f
    }
    Canvas(modifier.fillMaxWidth().height(height).clip(MersalShapes.pill)) {
        val radius = CornerRadius(this.size.height / 2f)
        drawRoundRect(track, cornerRadius = radius)
        // Fills from the start edge: the right one in a right-to-left layout.
        scale(scaleX = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, scaleY = 1f) {
            if (progress == null) {
                val w = this.size.width * 0.35f
                drawRoundRect(fill, topLeft = Offset(this.size.width * sweep, 0f), size = Size(w, this.size.height), cornerRadius = radius)
            } else if (animated > 0f) {
                drawRoundRect(fill, size = Size(this.size.width * animated, this.size.height), cornerRadius = radius)
            }
        }
    }
}

enum class FileKind { Image, Video, Document, Text, Link, Other }

private val imageExt = setOf("jpg", "jpeg", "png", "gif", "heic", "heif", "webp", "bmp", "tif", "tiff", "svg")
private val videoExt = setOf("mp4", "mov", "m4v", "avi", "mkv", "webm", "3gp")
private val docExt = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "key", "pages", "numbers", "rtf", "odt", "txt", "md", "csv")

fun fileKindOf(name: String): FileKind {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        in imageExt -> FileKind.Image
        in videoExt -> FileKind.Video
        in docExt -> FileKind.Document
        else -> FileKind.Other
    }
}

@Composable
fun FileKind.tint(): Color {
    val colors = mersalColors
    return when (this) {
        FileKind.Image -> colors.success
        FileKind.Video -> if (colors.isDark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
        FileKind.Document -> colors.primary
        FileKind.Link -> colors.primaryEnd
        FileKind.Text, FileKind.Other -> colors.muted
    }
}

/**
 * Rounded square tinted by [kind] (or [tint], e.g. on a dark bubble), showing [label] (a file extension, or a short glyph for text and
 * links).
 */
@Composable
fun FileTile(kind: FileKind, label: String, modifier: Modifier = Modifier, size: Dp = 44.dp, tint: Color = kind.tint()) {
    Box(
        modifier
            .size(size)
            .clip(MersalShapes.tile)
            .background(tint.copy(alpha = 0.15f))
            .border(1.dp, tint.copy(alpha = 0.25f), MersalShapes.tile),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = tint,
            fontSize = if (label.length > 3) 10.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Extension label for a file tile: up to four upper-case chars, or a dot for none. */
fun extensionLabel(name: String): String {
    val ext = name.substringAfterLast('.', "")
    return if (ext.isEmpty() || ext.length > 5) "•" else ext.take(4).uppercase()
}

@Composable
fun VSpace(height: Dp) = Spacer(Modifier.height(height))
