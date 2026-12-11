package com.aslan.mersal.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.FileKind
import com.aslan.mersal.ui.components.FileTile
import com.aslan.mersal.ui.components.LineIcon
import com.aslan.mersal.ui.components.MersalIcon
import com.aslan.mersal.ui.components.MersalMark
import com.aslan.mersal.ui.components.extensionLabel
import com.aslan.mersal.ui.components.fileKindOf
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Devices placed on each ring of the Orbit radar; more are listed under it. */
private const val PER_RING = 6

/** The Mersal mark, its name and the settings button, atop the Orbit home. */
@Composable
private fun HomeHeader(onOpenSettings: () -> Unit) {
    val c = mersalColors
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MersalMark(Modifier.size(28.dp))
        Spacer(Modifier.width(Spacing.sm))
        Text(
            LocalStrings.current.appName,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = c.onBackground,
            modifier = Modifier.weight(1f),
        )
        SettingsButton(onOpenSettings)
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    val s = LocalStrings.current
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = s.settings }) {
        LineIcon(MersalIcon.Settings, mersalColors.onBackground, Modifier.size(22.dp))
    }
}

/**
 * The Orbit home: this device in the middle of a radar, its devices on the inner ring and new ones
 * (to pair with) on the outer ring. A device opens its thread; a new one asks to pair.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrbitHome(
    vm: MersalViewModel,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    selected: String? = null,
) {
    val devices by vm.devices.collectAsState()
    val localName by vm.controller.localName.collectAsState()
    val policy by vm.controller.policy.collectAsState()
    val s = LocalStrings.current
    val c = mersalColors
    val (mine, fresh) = devices.partition { it.paired || it.last != null }
    val inner = mine.take(PER_RING)
    val outer = fresh.take(PER_RING)
    val overflow = mine.drop(PER_RING) + fresh.drop(PER_RING)
    val open = { d: DeviceSummary -> if (d.paired || d.last != null) onOpen(d.deviceId) else vm.controller.pair(d.deviceId) }

    Column(modifier.fillMaxSize().background(c.background)) {
        HomeHeader(onOpenSettings)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(
                s.whosNearby,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = c.onBackground,
                modifier = Modifier.padding(horizontal = Spacing.lg),
            )
            Text(
                if (devices.isEmpty()) s.lookingForDevices else s.orbitHint,
                style = MaterialTheme.typography.bodyMedium,
                color = c.muted,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            )
            BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = Spacing.sm), contentAlignment = Alignment.Center) {
                val side = min(maxWidth, 440.dp)
                Box(Modifier.size(side)) {
                    Rings(Modifier.fillMaxSize())
                    You(localName, Modifier.align(Alignment.Center))
                    inner.forEachIndexed { i, d ->
                        OrbitNode(d, side, radius = 0.29f, angle = angleOf(i, inner.size, TOP), selected = d.deviceId == selected) { open(d) }
                    }
                    outer.forEachIndexed { i, d ->
                        OrbitNode(d, side, radius = 0.43f, angle = angleOf(i, outer.size, outerStart(inner.size)), selected = false) { open(d) }
                    }
                }
            }
            if (overflow.isNotEmpty()) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = Spacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    overflow.forEach { d -> DeviceChip(d, onClick = { open(d) }) }
                }
            }
        }
        PolicyChip(policy, onClick = onOpenSettings)
    }
}

private const val TOP = (-PI / 2).toFloat()

/** The angle of the [i]th of [n] devices spread evenly around a ring from [start]. */
private fun angleOf(i: Int, n: Int, start: Float): Float = start + 2 * PI.toFloat() / n.coerceAtLeast(1) * i

/**
 * Where the outer ring starts: halfway between the inner ring's first two devices (opposite the
 * only one, if one), so a device on each ring never lines up with one on the other.
 */
private fun outerStart(innerCount: Int): Float = when (innerCount) {
    0 -> TOP
    else -> TOP + PI.toFloat() / innerCount
}

@Composable
private fun Rings(modifier: Modifier) {
    val c = mersalColors
    val phase by rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing), RepeatMode.Restart),
    )
    Canvas(modifier) {
        // The rings the nodes sit on: 0.43 and 0.29 of the radar's side (see OrbitHome).
        val side = size.minDimension
        val r = side / 2
        val center = Offset(size.width / 2, size.height / 2)
        val hairline = Stroke(1.dp.toPx())
        drawCircle(c.outline, side * 0.43f, center, style = hairline)
        drawCircle(c.outline, side * 0.29f, center, style = hairline)
        drawCircle(c.primary, r * (0.12f + 0.8f * phase), center, alpha = (1f - phase) * 0.35f, style = Stroke(1.5.dp.toPx()))
        drawCircle(c.primary, r * 0.2f, center, alpha = 0.10f)
    }
}

@Composable
private fun You(localName: String, modifier: Modifier) {
    val c = mersalColors
    val s = LocalStrings.current
    Column(
        modifier
            .size(76.dp)
            .clip(MersalShapes.pill)
            .background(c.surface)
            .border(2.dp, c.action, MersalShapes.pill),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(s.you, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = c.onBackground)
        Text(
            s.standalone(displaySafe(localName, 24)),
            style = MaterialTheme.typography.labelSmall,
            color = c.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

private val NodeWidth = 92.dp
private val NodeAvatar = 52.dp

/** A device on the radar at [radius] (of the radar's side) and [angle], its avatar centered there. */
@Composable
private fun OrbitNode(d: DeviceSummary, side: Dp, radius: Float, angle: Float, selected: Boolean, onClick: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    val mine = d.paired || d.last != null
    val x = side / 2 + side * radius * cos(angle) - NodeWidth / 2
    val y = side / 2 + side * radius * sin(angle) - NodeAvatar / 2
    Column(
        Modifier
            .offset(x, y)
            .width(NodeWidth)
            .clip(MersalShapes.button)
            .background(if (selected) c.surfaceElevated else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            DeviceAvatar(
                d.platform,
                size = NodeAvatar,
                online = d.nearby,
                modifier = Modifier.border(2.dp, if (mine) c.action else c.accentFill, MersalShapes.pill).padding(3.dp),
            )
            if (d.unread > 0) UnreadBadge(d.unread, Modifier.align(Alignment.TopEnd))
        }
        Text(
            s.standalone(displaySafe(d.name, 40)),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = c.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
    val c = mersalColors
    Box(
        modifier.sizeIn(minWidth = 20.dp, minHeight = 20.dp).clip(MersalShapes.pill).background(c.accentFill).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = c.onAccentFill,
        )
    }
}

/** A pill for a device: its dot (green nearby, grey away, amber new), name and unread count. */
@Composable
private fun DeviceChip(d: DeviceSummary, onClick: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    val mine = d.paired || d.last != null
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(MersalShapes.pill)
            .background(c.surface)
            .border(1.dp, c.outline, MersalShapes.pill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            Modifier.size(8.dp).clip(MersalShapes.pill).background(
                when {
                    !mine -> c.accentFill
                    d.nearby -> c.success
                    else -> c.muted
                },
            ),
        )
        Text(
            s.standalone(displaySafe(d.name, 32)) + if (mine) "" else " · ${s.badgeNew}",
            style = MaterialTheme.typography.labelLarge,
            color = c.onBackground,
            maxLines = 1,
        )
        if (d.unread > 0) UnreadBadge(d.unread)
    }
}

/**
 * The Calm home: one big Send something button (it asks which device when more than one can take
 * it), the devices as chips, and the last few things received.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalmHome(
    vm: MersalViewModel,
    picker: FilePicker,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val devices by vm.devices.collectAsState()
    val entries by vm.entries.collectAsState()
    val localName by vm.controller.localName.collectAsState()
    val policy by vm.controller.policy.collectAsState()
    val s = LocalStrings.current
    val c = mersalColors
    var choosing by remember { mutableStateOf(false) }
    val targets = devices.filter { it.paired && it.nearby }
    val recent = remember(entries) { entries.asReversed().filter { it.direction == Direction.In }.take(5) }
    val sendTo = { id: String ->
        vm.sendFiles(id, picker)
        onOpen(id)
    }

    Column(modifier.fillMaxSize().background(c.background)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            Row(Modifier.fillMaxWidth().padding(top = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.visibleAs(localName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.muted,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                )
                SettingsButton(onOpenSettings)
            }
            SendCard(onClick = {
                when (targets.size) {
                    1 -> sendTo(targets.single().deviceId)
                    else -> choosing = true
                }
            })
            if (devices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SectionTitle(s.devices)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        devices.forEach { d ->
                            DeviceChip(d, onClick = {
                                if (d.paired || d.last != null) onOpen(d.deviceId) else vm.controller.pair(d.deviceId)
                            })
                        }
                    }
                }
            } else {
                Text(s.lookingForDevices, style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                SectionTitle(s.recentlyReceived)
                if (recent.isEmpty()) {
                    Text(s.nothingReceivedYet, style = MaterialTheme.typography.bodyMedium, color = c.muted)
                }
                recent.forEach { e -> RecentRow(e, onClick = { onOpen(e.deviceId) }) }
            }
            Spacer(Modifier.height(Spacing.sm))
        }
        PolicyChip(policy, onClick = onOpenSettings)
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            shape = MersalShapes.dialog,
            title = { Text(s.sendTo) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    if (targets.isEmpty()) Text(s.noDeviceToSendTo, color = c.muted)
                    targets.forEach { d ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(MersalShapes.button)
                                .clickable(role = Role.Button) { choosing = false; sendTo(d.deviceId) }
                                .padding(Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DeviceAvatar(d.platform, size = 40.dp, online = true)
                            Spacer(Modifier.width(Spacing.md))
                            Text(
                                s.standalone(displaySafe(d.name, 40)),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.onBackground,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(s.cancel) } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = mersalColors.onBackground)
}

@Composable
private fun SendCard(onClick: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.dialog)
            // Navy on the light theme; on the dark one the navy would vanish, so the lighter surface.
            .background(if (c.isDark) c.surfaceElevated else c.sidebar)
            .border(1.dp, if (c.isDark) c.outline else c.sidebar, MersalShapes.dialog)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.xl, vertical = Spacing.xl + Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        Box(
            Modifier.size(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).background(c.action),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(MersalIcon.Up, c.onAction, Modifier.size(28.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(s.sendSomething, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = c.onSidebar)
            Text(s.sendSomethingHint, style = MaterialTheme.typography.bodyLarge, color = c.mutedOnSidebar)
        }
    }
}

@Composable
private fun RecentRow(e: ThreadEntry, onClick: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(c.surface)
            .border(1.dp, c.divider, MersalShapes.button)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (val content = e.content) {
            is EntryContent.Files -> {
                val name = content.files.first().name
                FileTile(fileKindOf(name), extensionLabel(name))
            }
            is EntryContent.Text -> FileTile(FileKind.Text, "Aa")
            is EntryContent.Link -> FileTile(FileKind.Link, "://")
        }
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(
                preview(e, s),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = c.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                s.standalone(displaySafe(e.peerName, 40)) + " · " + s.standalone(formatTimeOfDay(e.atMillis)),
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
                maxLines = 1,
            )
        }
    }
}
