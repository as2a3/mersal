package com.aslan.mersal.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** Line icons drawn on a 24-unit grid. [Back] and [Send] point along the reading direction. */
enum class MersalIcon { Back, Send, Up, Attach, Settings, More, Copy }

@Composable
fun LineIcon(icon: MersalIcon, color: Color, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val mirrored = rtl && (icon == MersalIcon.Back || icon == MersalIcon.Send)
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val stroke = Stroke(width = 1.9f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(vararg xy: Float) = drawPath(
            Path().apply {
                moveTo(xy[0] * u, xy[1] * u)
                for (i in 2 until xy.size step 2) lineTo(xy[i] * u, xy[i + 1] * u)
            },
            color,
            style = stroke,
        )
        scale(scaleX = if (mirrored) -1f else 1f, scaleY = 1f) {
            when (icon) {
                MersalIcon.Back -> line(15f, 5f, 8f, 12f, 15f, 19f)
                MersalIcon.Send -> {
                    line(5f, 12f, 18f, 12f)
                    line(13f, 6f, 19f, 12f, 13f, 18f)
                }
                MersalIcon.Up -> {
                    line(12f, 19f, 12f, 6f)
                    line(6f, 11f, 12f, 5f, 18f, 11f)
                }
                MersalIcon.Attach -> {
                    line(12f, 5f, 12f, 19f)
                    line(5f, 12f, 19f, 12f)
                }
                MersalIcon.Settings -> {
                    line(4f, 7f, 13f, 7f)
                    line(19f, 7f, 20f, 7f)
                    line(4f, 17f, 7f, 17f)
                    line(13f, 17f, 20f, 17f)
                    drawCircle(color, 2.2f * u, p(16f, 7f), style = stroke)
                    drawCircle(color, 2.2f * u, p(10f, 17f), style = stroke)
                }
                MersalIcon.More -> listOf(5f, 12f, 19f).forEach { drawCircle(color, 1.8f * u, p(12f, it)) }
                MersalIcon.Copy -> {
                    drawRoundRect(color, p(8f, 8f), Size(12f * u, 12f * u), CornerRadius(2f * u), style = stroke)
                    line(4f, 16f, 4f, 6f, 6f, 4f, 16f, 4f)
                }
            }
        }
    }
}

// The Mersal dove, from art/logo/mersal-mark.svg (its 1024 canvas, cropped to the mark).
private const val MARK_X = 236f
private const val MARK_Y = 212f
private const val MARK_SIZE = 560f
private const val WING = "M444 370 C446 294 464 252 488 228 C534 278 566 346 574 402 Z"
private const val BODY = "M764 348 Q730 378 704 388 C700 476 616 588 492 646 C402 688 316 694 246 668 " +
    "C304 636 352 598 396 544 C332 456 308 338 336 232 C432 288 502 358 546 426 C578 362 626 322 676 328 " +
    "Q724 332 764 348 Z"

/** The dove's wing and body, parsed once per composition. */
@Composable
internal fun rememberMarkPaths(): Pair<Path, Path> = remember {
    PathParser().parsePathString(WING).toPath() to PathParser().parsePathString(BODY).toPath()
}

/** The Mersal dove in the brand colors: sky wing, teal body, amber eye. */
@Composable
fun MersalMark(modifier: Modifier) {
    val (wing, body) = rememberMarkPaths()
    Canvas(modifier) { drawMark(wing, body) }
}

/** The wing turns about this point, where it meets the body (in the mark's 1024 canvas). */
private val WING_ROOT = Offset(530f, 396f)

/**
 * Draws the dove in a square of [side] at this scope's origin, at [alpha]: its wing turned by
 * [wingDegrees] about its root, its eye scaled by [eyeScale].
 */
internal fun DrawScope.drawMark(
    wing: Path,
    body: Path,
    wingDegrees: Float = 0f,
    eyeScale: Float = 1f,
    side: Float = size.minDimension,
    alpha: Float = 1f,
) {
    val k = side / MARK_SIZE
    scale(k, k, pivot = Offset.Zero) {
        translate(-MARK_X, -MARK_Y) {
            rotate(wingDegrees, pivot = WING_ROOT) {
                drawPath(wing, Color(0xFF38BDF8), alpha = 0.55f * alpha)
            }
            drawPath(body, Color(0xFF2DD4BF), alpha = alpha)
            if (eyeScale > 0f) drawCircle(Color(0xFFF59E0B), 28f * eyeScale, Offset(764f, 292f), alpha = alpha)
        }
    }
}
