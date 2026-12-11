package com.aslan.mersal.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.ui.components.drawMark
import com.aslan.mersal.ui.components.rememberMarkPaths
import kotlin.math.PI
import kotlin.math.sin

/** The splash's ground: the same navy as the platforms' launch screens, so the hand-off is seamless. */
val SplashBackground = Color(0xFF0B1020)

/** The animation's length; the fade into the app follows it. */
private const val ANIMATION_MS = 1500
private const val FADE_MS = 280

/**
 * The launch splash: the dove pops in, beats its wing twice and lifts off a little while a radar
 * ring goes out behind it and the name fades in below; then it all fades into the app, and
 * [onFinished] is called. It covers the app and takes every touch until then.
 */
@Composable
fun Splash(onFinished: () -> Unit, modifier: Modifier = Modifier) {
    val progress = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(ANIMATION_MS, easing = LinearEasing))
        fade.animateTo(0f, tween(FADE_MS))
        onFinished()
    }
    val (wing, body) = rememberMarkPaths()
    val name = LocalStrings.current.appName

    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(SplashBackground)
            .pointerInput(Unit) {
                // Nothing beneath is touched while it shows.
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            }
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Canvas(Modifier.size(200.dp)) {
                val p = progress.value
                val ring = segment(p, 0.25f, 0.95f)
                if (ring > 0f && ring < 1f) {
                    drawCircle(
                        Color(0xFF2DD4BF),
                        // Stays inside the canvas, clear of the name below.
                        radius = size.minDimension * (0.2f + 0.29f * easeOut(ring)),
                        alpha = 0.45f * (1f - ring),
                        style = Stroke(1.5.dp.toPx()),
                    )
                }
                val pop = segment(p, 0f, 0.35f)
                val grow = 0.6f + 0.4f * easeOutBack(pop)
                val lift = easeInOut(segment(p, 0.6f, 0.95f))
                // Two damped wing beats.
                val beat = segment(p, 0.15f, 0.75f)
                val wingDegrees = if (beat <= 0f || beat >= 1f) 0f else -38f * sin(beat * 4 * PI.toFloat()) * (1f - 0.6f * beat)
                val eye = easeOutBack(segment(p, 0.3f, 0.5f))
                val markSide = size.minDimension * 0.5f
                translate(left = 8.dp.toPx() * lift, top = -10.dp.toPx() * lift) {
                    scale(grow, pivot = Offset(size.width / 2, size.height / 2)) {
                        translate((size.width - markSide) / 2, (size.height - markSide) / 2) {
                            drawMark(wing, body, wingDegrees, eye, side = markSide, alpha = segment(p, 0f, 0.2f))
                        }
                    }
                }
            }
            val word = easeOut(segment(progress.value, 0.45f, 0.75f))
            Text(
                name,
                color = Color(0xFFE6EAF5),
                fontSize = 32.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp,
                modifier = Modifier.graphicsLayer {
                    alpha = word
                    translationY = (1f - word) * 12.dp.toPx()
                },
            )
        }
    }
}

/** [p]'s progress through the part of the animation from [start] to [end], clamped to 0..1. */
private fun segment(p: Float, start: Float, end: Float): Float = ((p - start) / (end - start)).coerceIn(0f, 1f)

private fun easeOut(x: Float): Float = 1f - (1f - x) * (1f - x) * (1f - x)

private fun easeInOut(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).let { it * it * it } / 2

/** Overshoots a little past 1 before settling, like a pop. */
private fun easeOutBack(x: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val t = x - 1f
    return 1f + c3 * t * t * t + c1 * t * t
}
