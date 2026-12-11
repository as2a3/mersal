package com.aslan.mersal.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.PrimaryButton
import com.aslan.mersal.ui.components.drawMark
import com.aslan.mersal.ui.components.rememberMarkPaths
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.ui.theme.HomeStyle
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.TextStore
import com.aslan.mersal.ui.theme.ThemeMode
import com.aslan.mersal.ui.theme.mersalColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Whether the intro has been seen. Call [init] once at startup with the platform's [TextStore];
 * until then (and in tests) it counts as seen, so nothing shows and nothing is saved.
 */
object AppOnboarding {
    private const val DONE = "done"
    private val _seen = MutableStateFlow(true)
    private var store: TextStore? = null

    val seen: StateFlow<Boolean> = _seen.asStateFlow()

    fun init(store: TextStore) {
        this.store = store
        _seen.value = store.load() == DONE
    }

    /** The intro was finished or skipped: it doesn't show again. */
    fun finish() {
        _seen.value = true
        try {
            store?.save(DONE)
        } catch (_: Exception) {
            // Best effort; see TextStore.save.
        }
    }
}

private const val PAGES = 4

/**
 * The first-launch intro: four pages to swipe or step through (what Mersal does, pairing,
 * privacy, and picking the look), with Skip on all but the last. [backHandler] steps back a page.
 * It covers the app and takes every touch until [onDone].
 */
@Composable
fun Onboarding(
    onDone: () -> Unit,
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    initialPage: Int = 0,
) {
    val c = mersalColors
    val s = LocalStrings.current
    val pager = rememberPagerState(initialPage, pageCount = { PAGES })
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == PAGES - 1
    backHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }

    Box(
        modifier
            .fillMaxSize()
            .background(c.background)
            .pointerInput(Unit) {
                // Nothing beneath is touched while it shows; the pager and buttons see touches first.
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            }
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.fillMaxSize().widthIn(max = 520.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Spacing.sm), contentAlignment = Alignment.CenterEnd) {
                if (!last) {
                    Text(
                        s.onboardingSkip,
                        style = MaterialTheme.typography.labelLarge,
                        color = c.muted,
                        modifier = Modifier
                            .clip(MersalShapes.button)
                            .selectable(selected = false, role = Role.Button, onClick = onDone)
                            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                    )
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    when (page) {
                        0 -> IntroPage(s.intro1Title, s.intro1Body) { SendArt() }
                        1 -> IntroPage(s.intro2Title, s.intro2Body) { PairArt() }
                        2 -> IntroPage(s.intro3Title, s.intro3Body) { LockArt() }
                        else -> IntroPage(s.intro4Title, s.intro4Body, artFirst = false) { LookChoices() }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                Dots(pager.currentPage, Modifier.semantics { contentDescription = s.pageOf(pager.currentPage + 1, PAGES) })
                PrimaryButton(
                    onClick = {
                        if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(if (last) s.onboardingStart else s.onboardingNext, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun IntroPage(title: String, body: String, artFirst: Boolean = true, art: @Composable () -> Unit) {
    val c = mersalColors
    if (artFirst) {
        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) { art() }
        Spacer(Modifier.height(Spacing.xl))
    }
    Text(
        title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
        color = c.onBackground,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(Spacing.md))
    Text(
        body,
        style = MaterialTheme.typography.bodyLarge,
        color = c.muted,
        textAlign = TextAlign.Center,
    )
    if (!artFirst) {
        Spacer(Modifier.height(Spacing.xl))
        art()
    }
}

/** The current page as a wide pill among dots. */
@Composable
private fun Dots(current: Int, modifier: Modifier) {
    val c = mersalColors
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(PAGES) { i ->
            val on = i == current
            val width by animateDpAsState(if (on) 22.dp else 8.dp)
            val color by animateColorAsState(if (on) c.action else c.outline)
            Box(Modifier.size(width = width, height = 8.dp).clip(MersalShapes.pill).background(color))
        }
    }
}

/** A phone and a computer, and the dove flying the dashed arc between them, over and over. */
@Composable
private fun SendArt() {
    val c = mersalColors
    val (wing, body) = rememberMarkPaths()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val t by rememberInfiniteTransition().animateFloat(
        0f,
        1f,
        infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
    )
    Box(Modifier.width(260.dp).fillMaxHeight()) {
        DeviceAvatar("android", Modifier.align(Alignment.BottomStart).padding(bottom = 36.dp), size = 72.dp)
        DeviceAvatar("desktop", Modifier.align(Alignment.BottomEnd).padding(bottom = 36.dp), size = 72.dp)
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // From above one avatar to above the other, in the reading direction.
            val start = Offset(if (rtl) w - 36.dp.toPx() else 36.dp.toPx(), h - 120.dp.toPx())
            val end = Offset(w - start.x, start.y)
            val control = Offset(w / 2, h * 0.02f)
            val arc = Path().apply {
                moveTo(start.x, start.y)
                quadraticTo(control.x, control.y, end.x, end.y)
            }
            drawPath(
                arc,
                c.outline,
                style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 8.dp.toPx()))),
            )
            val u = t
            val x = (1 - u) * (1 - u) * start.x + 2 * (1 - u) * u * control.x + u * u * end.x
            val y = (1 - u) * (1 - u) * start.y + 2 * (1 - u) * u * control.y + u * u * end.y
            val side = 56.dp.toPx()
            // Fades in as it leaves and out as it lands.
            val alpha = (minOf(u, 1 - u) * 6f).coerceIn(0f, 1f)
            val beat = -30f * kotlin.math.sin(u * 6 * kotlin.math.PI.toFloat())
            translate(x - side / 2, y - side / 2) {
                if (rtl) {
                    // The mark faces right; in RTL it flies leftwards, so mirror it.
                    scale(-1f, 1f, pivot = Offset(side / 2, side / 2)) {
                        drawMark(wing, body, beat, side = side, alpha = alpha)
                    }
                } else {
                    drawMark(wing, body, beat, side = side, alpha = alpha)
                }
            }
        }
    }
}

/** Two devices showing the same four-digit code, joined by a check. */
@Composable
private fun PairArt() {
    val c = mersalColors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        CodeDevice("android")
        Box(
            Modifier.size(36.dp).clip(MersalShapes.pill).background(c.success),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val sw = size.width * 0.16f
                drawLine(c.onAction, Offset(size.width * 0.12f, size.height * 0.52f), Offset(size.width * 0.4f, size.height * 0.8f), sw, StrokeCap.Round)
                drawLine(c.onAction, Offset(size.width * 0.4f, size.height * 0.8f), Offset(size.width * 0.88f, size.height * 0.22f), sw, StrokeCap.Round)
            }
        }
        CodeDevice("desktop")
    }
}

@Composable
private fun CodeDevice(platform: String) {
    val c = mersalColors
    Column(
        Modifier
            .clip(MersalShapes.card)
            .background(c.surface)
            .border(1.dp, c.divider, MersalShapes.card)
            .padding(horizontal = Spacing.md, vertical = Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        DeviceAvatar(platform, size = 52.dp)
        Text(
            // An example code; real ones are drawn at random. Digits always read left to right.
            "⁦4829⁩",
            color = c.onBackground,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 4.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** A padlock in a soft disc. */
@Composable
private fun LockArt() {
    val c = mersalColors
    Box(Modifier.size(200.dp).clip(MersalShapes.pill).background(c.action.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(120.dp)) {
            val w = size.width
            val stroke = Stroke(w * 0.075f, cap = StrokeCap.Round)
            // Shackle: a rounded arch above the body.
            drawArc(
                c.action,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w * 0.27f, w * 0.06f),
                size = Size(w * 0.46f, w * 0.46f),
                style = stroke,
            )
            drawLine(c.action, Offset(w * 0.27f, w * 0.29f), Offset(w * 0.27f, w * 0.44f), stroke.width, StrokeCap.Round)
            drawLine(c.action, Offset(w * 0.73f, w * 0.29f), Offset(w * 0.73f, w * 0.44f), stroke.width, StrokeCap.Round)
            drawRoundRect(c.action, Offset(w * 0.14f, w * 0.42f), Size(w * 0.72f, w * 0.54f), CornerRadius(w * 0.12f))
            // Keyhole.
            drawCircle(c.onAction, w * 0.07f, Offset(w * 0.5f, w * 0.63f))
            drawLine(c.onAction, Offset(w * 0.5f, w * 0.65f), Offset(w * 0.5f, w * 0.8f), w * 0.06f, StrokeCap.Round)
        }
    }
}

/** Page four's choices: light or dark, the home style and the accent color, applied at once. */
@Composable
private fun LookChoices() {
    val c = mersalColors
    val s = LocalStrings.current
    val appearance by AppAppearance.current.collectAsState()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
        Segmented(
            options = listOf(ThemeMode.System to s.modeSystem, ThemeMode.Light to s.modeLight, ThemeMode.Dark to s.modeDark),
            selected = appearance.mode,
            onSelect = AppAppearance::setMode,
        )
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(HomeStyle.Threads to s.styleThreads, HomeStyle.Orbit to s.styleOrbit, HomeStyle.Calm to s.styleCalm).forEach { (style, name) ->
                val on = appearance.style == style
                Column(
                    Modifier
                        .weight(1f)
                        .clip(MersalShapes.button)
                        .background(if (on) c.primary.copy(alpha = 0.10f) else c.surface)
                        .border(1.dp, if (on) c.primary.copy(alpha = 0.55f) else c.divider, MersalShapes.button)
                        .selectable(selected = on, role = Role.RadioButton, onClick = { AppAppearance.setStyle(style) })
                        .padding(Spacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    StylePreview(style, Modifier.size(56.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (on) c.onBackground else c.muted,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Swatches(appearance.palette, AppAppearance::setPalette)
        }
    }
}
