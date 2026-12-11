package com.aslan.mersal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.i18n.Strings
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.LineIcon
import com.aslan.mersal.ui.components.MersalIcon
import com.aslan.mersal.ui.components.MersalMark
import com.aslan.mersal.ui.components.RadarPulse
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

/** The colors the device list is drawn in: the page's, or the sidebar's on wide windows. */
private data class ListPalette(
    val background: Color,
    val text: Color,
    val muted: Color,
    val selected: Color,
    val newOutline: Color,
)

@Composable
private fun listPalette(sidebar: Boolean): ListPalette {
    val c = mersalColors
    return if (sidebar) {
        ListPalette(c.sidebar, c.onSidebar, c.mutedOnSidebar, c.sidebarSelected, c.mutedOnSidebar.copy(alpha = 0.45f))
    } else {
        ListPalette(c.background, c.onBackground, c.muted, c.surfaceElevated, c.outline)
    }
}

/**
 * Every device, with its latest message: the phone's home screen, and the sidebar ([sidebar]) on
 * wide windows, where the [selected] device's row is highlighted.
 */
@Composable
fun DeviceList(
    vm: MersalViewModel,
    sidebar: Boolean,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    selected: String? = null,
) {
    val devices by vm.devices.collectAsState()
    val policy by vm.controller.policy.collectAsState()
    val s = LocalStrings.current
    val p = listPalette(sidebar)
    val (mine, fresh) = devices.partition { it.paired || it.last != null }

    Column(modifier.fillMaxSize().background(p.background)) {
        Row(
            Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MersalMark(Modifier.size(28.dp))
            Spacer(Modifier.width(Spacing.sm))
            Text(
                s.appName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = p.text,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(44.dp)) {
                LineIcon(MersalIcon.Settings, p.text, Modifier.size(22.dp))
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (devices.isEmpty()) {
                item(key = "empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = Spacing.xxl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RadarPulse(size = 112.dp)
                        Spacer(Modifier.size(Spacing.md))
                        Text(
                            s.lookingForDevices,
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.muted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            if (mine.isNotEmpty()) {
                item(key = "mine-label") { SectionLabel(s.devices, p) }
                items(mine, key = { it.deviceId }) { d ->
                    DeviceRow(d, p, sidebar, selected = d.deviceId == selected, onClick = { onOpen(d.deviceId) })
                }
            }
            if (fresh.isNotEmpty()) {
                item(key = "new-label") { SectionLabel(s.newNearby, p, Modifier.padding(top = Spacing.md)) }
                items(fresh, key = { it.deviceId }) { d ->
                    NewDeviceRow(d, p, sidebar, onPair = { vm.controller.pair(d.deviceId) })
                }
            }
        }
        PolicyChip(policy, onClick = onOpenSettings, sidebar = sidebar)
    }
}

@Composable
private fun SectionLabel(text: String, p: ListPalette, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = p.muted,
        modifier = modifier.padding(horizontal = Spacing.sm, vertical = Spacing.sm),
    )
}

@Composable
private fun DeviceRow(d: DeviceSummary, p: ListPalette, sidebar: Boolean, selected: Boolean, onClick: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(if (selected) p.selected else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceAvatar(d.platform, online = d.nearby, onSidebar = sidebar)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(
                s.standalone(displaySafe(d.name, 40)),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                d.last?.let { preview(it, s) } ?: status(d, s),
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(Spacing.sm))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            d.last?.let { Text(s.standalone(formatTimeOfDay(it.atMillis)), style = MaterialTheme.typography.labelSmall, color = p.muted) }
            if (d.unread > 0) {
                Box(
                    Modifier.sizeIn(minWidth = 20.dp, minHeight = 20.dp).clip(MersalShapes.pill).background(c.accentFill)
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (d.unread > 99) "99+" else d.unread.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = c.onAccentFill,
                    )
                }
            }
        }
    }
}

@Composable
private fun NewDeviceRow(d: DeviceSummary, p: ListPalette, sidebar: Boolean, onPair: () -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(MersalShapes.button)
            .border(1.dp, p.newOutline, MersalShapes.button)
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceAvatar(d.platform, online = d.nearby, onSidebar = sidebar)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(
                s.standalone(displaySafe(d.name, 40)),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                d.platform?.let { s.platformName(it) } ?: s.notPaired,
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(Spacing.sm))
        Button(
            onClick = onPair,
            shape = MersalShapes.button,
            colors = ButtonDefaults.buttonColors(containerColor = c.accentFill, contentColor = c.onAccentFill),
            contentPadding = PaddingValues(horizontal = Spacing.lg),
            modifier = Modifier.heightIn(min = 40.dp),
        ) { Text(s.pair, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
internal fun PolicyChip(policy: ReceivePolicy, onClick: () -> Unit, sidebar: Boolean = false) {
    val p = listPalette(sidebar)
    val s = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(Spacing.md)
            .clip(MersalShapes.button)
            .border(1.dp, p.newOutline, MersalShapes.button)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(Modifier.size(8.dp).clip(MersalShapes.pill).background(mersalColors.success))
        Text(
            if (policy == ReceivePolicy.ASK) s.receivingAsk else s.receivingOnlyMine,
            style = MaterialTheme.typography.bodyMedium,
            color = p.muted,
        )
    }
}

/** A one-line preview of [e] for the device list. */
internal fun preview(e: ThreadEntry, s: Strings): String {
    val text = when (val c = e.content) {
        is EntryContent.Files ->
            if (c.files.size == 1) s.standalone(displayFileName(c.files.single().name, 60)) else s.fileCount(c.files.size)
        is EntryContent.Text -> displaySafe(c.text.replace('\n', ' '), 80)
        is EntryContent.Link -> s.standalone(displaySafe(c.url, 80))
    }
    return if (e.direction == Direction.Out) s.fromYou(text) else text
}

/** The device's state, worded for its row and thread header. */
internal fun status(d: DeviceSummary, s: Strings): String = when {
    !d.paired -> s.notPaired
    d.nearby -> "${s.badgePaired} · ${s.onThisNetwork}"
    else -> "${s.badgePaired} · ${s.notNearby}"
}
