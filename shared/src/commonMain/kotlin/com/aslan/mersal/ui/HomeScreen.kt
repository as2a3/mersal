package com.aslan.mersal.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.FileKind
import com.aslan.mersal.ui.components.FileTile
import com.aslan.mersal.ui.components.GradientButton
import com.aslan.mersal.ui.components.GradientProgressBar
import com.aslan.mersal.ui.components.MersalCard
import com.aslan.mersal.ui.components.QuietButton
import com.aslan.mersal.ui.components.RadarPulse
import com.aslan.mersal.ui.components.ScreenContainer
import com.aslan.mersal.ui.components.SectionHeader
import com.aslan.mersal.ui.components.StatusBadge
import com.aslan.mersal.ui.components.TonalButton
import com.aslan.mersal.ui.components.extensionLabel
import com.aslan.mersal.ui.components.fileKindOf
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

@Composable
fun HomeScreen(vm: MersalViewModel, picker: FilePicker, onOpenSettings: () -> Unit) {
    val c = vm.controller
    val name by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    val nearby by c.nearby.collectAsState()
    val received by vm.received.collectAsState()
    val sending by vm.sendStatus.collectAsState()
    var textTarget by remember { mutableStateOf<NearbyDevice?>(null) }

    ScreenContainer {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            contentPadding = PaddingValues(top = Spacing.lg, bottom = Spacing.xxl),
        ) {
            item(key = "hero") {
                HeroCard(
                    name = displaySafe(name, 64),
                    status = if (policy == ReceivePolicy.ASK) "Receiving: ask me" else "Receiving: only my devices",
                    onOpenSettings = onOpenSettings,
                )
            }
            itemsIndexed(sending, key = { i, _ -> "send-$i" }) { _, line ->
                SendingCard(line, Modifier.animateItem())
            }
            item(key = "nearby-header") { SectionHeader("Nearby", Modifier.padding(top = Spacing.sm), count = nearby.size) }
            if (nearby.isEmpty()) item(key = "nearby-empty") { NearbyEmpty(Modifier.animateItem()) }
            items(nearby, key = { it.deviceId }) { d ->
                DeviceCard(
                    d,
                    onSendFile = { vm.sendFiles(d.deviceId, picker) },
                    onSendText = { textTarget = d },
                    onUnpair = { c.unpair(d.deviceId) },
                    onPair = { c.pair(d.deviceId) },
                    modifier = Modifier.animateItem(),
                )
            }
            item(key = "received-header") {
                SectionHeader("Received", Modifier.padding(top = Spacing.md), count = received.size)
            }
            if (received.isEmpty()) {
                item(key = "received-empty") {
                    MersalCard(Modifier.fillMaxWidth().animateItem(), padding = PaddingValues(Spacing.xl)) {
                        Text(
                            "Nothing received yet",
                            style = MaterialTheme.typography.bodyMedium,
                            color = mersalColors.muted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            items(received) { r -> ReceivedRow(r, vm, Modifier.animateItem()) }
        }
    }
    textTarget?.let { d ->
        SendTextDialog(onSend = { vm.sendText(d.deviceId, it) }, onDismiss = { textTarget = null })
    }
}

@Composable
private fun HeroCard(name: String, status: String, onOpenSettings: () -> Unit) {
    val colors = mersalColors
    val ink = colors.onPrimary
    Box(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.card)
            .background(colors.brand)
            .background(
                Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.22f), Color.Transparent),
                    radius = 600f,
                ),
            )
            .padding(Spacing.xl),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).clip(MersalShapes.pill).background(ink.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name.trim().take(1).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                    )
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onOpenSettings,
                    shape = MersalShapes.pill,
                    colors = ButtonDefaults.buttonColors(containerColor = ink.copy(alpha = 0.14f), contentColor = ink),
                    contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 36.dp),
                ) { Text("Settings", style = MaterialTheme.typography.labelLarge) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    name,
                    style = MaterialTheme.typography.headlineMedium,
                    color = ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(MersalShapes.pill).background(ink.copy(alpha = 0.75f)))
                    Spacer(Modifier.width(Spacing.sm))
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.85f))
                }
            }
        }
    }
}

/** The percentage at the end of a "Sending to X… n%" line, or null when it has none. */
private fun sendFraction(line: String): Float? =
    Regex("""(\d{1,3})%$""").find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { it.coerceIn(0, 100) / 100f }

@Composable
private fun SendingCard(line: String, modifier: Modifier = Modifier) {
    MersalCard(modifier.fillMaxWidth()) {
        Text(line, style = MaterialTheme.typography.titleSmall, color = mersalColors.onBackground)
        Spacer(Modifier.size(Spacing.md))
        GradientProgressBar(sendFraction(line))
    }
}

@Composable
private fun NearbyEmpty(modifier: Modifier = Modifier) {
    MersalCard(modifier.fillMaxWidth(), padding = PaddingValues(vertical = Spacing.xl, horizontal = Spacing.lg)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            RadarPulse(size = 112.dp)
            Spacer(Modifier.size(Spacing.md))
            Text(
                "No devices found yet",
                style = MaterialTheme.typography.bodyMedium,
                color = mersalColors.muted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(
    d: NearbyDevice,
    onSendFile: () -> Unit,
    onSendText: () -> Unit,
    onUnpair: () -> Unit,
    onPair: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = mersalColors
    MersalCard(modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeviceAvatar(d.platform)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f)) {
                Text(
                    displaySafe(d.name, 40),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(displaySafe(d.platform, 20), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            Spacer(Modifier.width(Spacing.sm))
            if (d.paired) StatusBadge("Paired", colors.success) else StatusBadge("New", colors.accent)
        }
        Spacer(Modifier.size(Spacing.md))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (d.paired) {
                GradientButton(onClick = onSendFile) { Text("Send file") }
                TonalButton(onClick = onSendText) { Text("Send text") }
                QuietButton(onClick = onUnpair) { Text("Unpair") }
            } else {
                GradientButton(onClick = onPair) { Text("Pair") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReceivedRow(item: ReceivedItem, vm: MersalViewModel, modifier: Modifier = Modifier) {
    val colors = mersalColors
    MersalCard(modifier.fillMaxWidth(), padding = PaddingValues(Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (item) {
                is ReceivedItem.File -> FileTile(fileKindOf(item.name), extensionLabel(item.name))
                is ReceivedItem.Text -> FileTile(FileKind.Text, "Aa")
                is ReceivedItem.Link -> FileTile(FileKind.Link, "://")
            }
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f)) {
                when (item) {
                    is ReceivedItem.File -> {
                        Text(
                            "${displayFileName(item.name, 60)} (${formatSize(item.size)})",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onBackground,
                        )
                        Text(
                            displayFileName(item.path, 120),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    is ReceivedItem.Text -> Text(
                        "Copied: " + displaySafe(item.text, 80),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onBackground,
                    )
                    is ReceivedItem.Link -> Text(
                        displaySafe(item.url, MAX_OPEN_URL),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primaryEnd,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val actions: List<Pair<String, () -> Unit>> = when (item) {
            is ReceivedItem.File ->
                vm.fileActions(item.path).map { it.label to it.run } +
                    (vm.revealFileLabel to { vm.revealFile(item.path) })
            is ReceivedItem.Text -> emptyList()
            is ReceivedItem.Link -> if (vm.canOpen(item.url)) listOf("Open" to { vm.openLink(item.url) }) else emptyList()
        }
        if (actions.isNotEmpty()) {
            Spacer(Modifier.size(Spacing.md))
            FlowRow(
                Modifier.padding(start = 44.dp + Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                actions.forEach { (label, run) -> TonalButton(onClick = run) { Text(label) } }
            }
        }
    }
}
