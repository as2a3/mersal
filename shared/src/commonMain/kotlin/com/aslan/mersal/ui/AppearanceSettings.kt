package com.aslan.mersal.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.ui.components.MersalCard
import com.aslan.mersal.ui.components.SectionHeader
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.ui.theme.HomeStyle
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.ThemeMode
import com.aslan.mersal.ui.theme.mersalColors

/** Settings' Appearance section: light or dark, and the home screen's style. */
@Composable
fun AppearanceSection() {
    val appearance by AppAppearance.current.collectAsState()
    val s = LocalStrings.current
    SectionHeader(s.appearance, Modifier.padding(top = Spacing.sm, start = Spacing.xs))
    MersalCard(Modifier.fillMaxWidth()) {
        Label(s.themeMode)
        Segmented(
            options = listOf(ThemeMode.System to s.modeSystem, ThemeMode.Light to s.modeLight, ThemeMode.Dark to s.modeDark),
            selected = appearance.mode,
            onSelect = AppAppearance::setMode,
        )
        Spacer(Modifier.size(Spacing.lg))
        Label(s.homeStyle)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(
                Triple(HomeStyle.Threads, s.styleThreads, s.styleThreadsHint),
                Triple(HomeStyle.Orbit, s.styleOrbit, s.styleOrbitHint),
                Triple(HomeStyle.Calm, s.styleCalm, s.styleCalmHint),
            ).forEach { (style, name, hint) ->
                StyleCard(style, name, hint, selected = appearance.style == style, onClick = { AppAppearance.setStyle(style) })
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = mersalColors.muted,
        modifier = Modifier.padding(bottom = Spacing.sm),
    )
}

/** A row of equal choices, the selected one filled. */
@Composable
internal fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val c = mersalColors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(c.surfaceElevated)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedButton)
                    .background(if (on) c.surface else Color.Transparent)
                    .then(if (on) Modifier.border(1.dp, c.outline, RoundedButton) else Modifier)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(value) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (on) c.onBackground else c.muted,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private val RoundedButton = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)

@Composable
private fun StyleCard(style: HomeStyle, name: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    val c = mersalColors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(if (selected) c.primary.copy(alpha = 0.10f) else c.surface)
            .border(1.dp, if (selected) c.primary.copy(alpha = 0.55f) else c.divider, MersalShapes.button)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StylePreview(style, Modifier.size(width = 56.dp, height = 56.dp))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = c.onBackground)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

/** A tiny drawing of each style: list rows, rings around a dot, one big block over chips. */
@Composable
internal fun StylePreview(style: HomeStyle, modifier: Modifier) {
    val c = mersalColors
    Canvas(modifier.clip(MersalShapes.tile).background(c.sidebar)) {
        val w = size.width
        val h = size.height
        val line = c.mutedOnSidebar.copy(alpha = 0.6f)
        when (style) {
            HomeStyle.Threads -> for (i in 0 until 3) {
                val y = h * (0.26f + i * 0.24f)
                drawCircle(c.action, w * 0.07f, Offset(w * 0.22f, y))
                drawLine(line, Offset(w * 0.36f, y), Offset(w * 0.82f, y), w * 0.06f, StrokeCap.Round)
            }
            HomeStyle.Orbit -> {
                val center = Offset(w / 2, h / 2)
                drawCircle(line, w * 0.38f, center, style = Stroke(w * 0.025f))
                drawCircle(line, w * 0.22f, center, style = Stroke(w * 0.025f))
                drawCircle(c.action, w * 0.08f, center)
                drawCircle(c.action, w * 0.06f, Offset(w * 0.5f, h * 0.12f))
                drawCircle(c.accentFill, w * 0.06f, Offset(w * 0.16f, h * 0.62f))
                drawCircle(c.action, w * 0.06f, Offset(w * 0.82f, h * 0.7f))
            }
            HomeStyle.Calm -> {
                drawRoundRect(c.action, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.36f), CornerRadius(w * 0.08f))
                for (i in 0 until 3) {
                    drawRoundRect(
                        line,
                        Offset(w * (0.16f + i * 0.24f), h * 0.64f),
                        Size(w * 0.18f, h * 0.14f),
                        CornerRadius(w * 0.07f),
                    )
                }
            }
        }
    }
}
