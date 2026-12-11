package com.aslan.mersal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.FileKind
import com.aslan.mersal.ui.components.FileTile
import com.aslan.mersal.ui.components.LineIcon
import com.aslan.mersal.ui.components.MersalIcon
import com.aslan.mersal.ui.components.PrimaryButton
import com.aslan.mersal.ui.components.ProgressBar
import com.aslan.mersal.ui.components.QuietButton
import com.aslan.mersal.ui.components.TonalButton
import com.aslan.mersal.ui.components.extensionLabel
import com.aslan.mersal.ui.components.fileKindOf
import com.aslan.mersal.ui.components.tint
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

/** "Not delivered", legible on both themes' outgoing bubbles. */
private val FailedOnBubble = Color(0xFFFCA5A5)

/** Received files show this many of their own actions; a send lists this many files, then "and N more". */
private const val MAX_FILES_SHOWN = 3

/**
 * The thread with one device: its messages, newest at the bottom, and the composer. [onBack] is null
 * in the two-pane layout, which has no back button. [wide] adds a Send files button to the header.
 */
@Composable
fun ThreadView(
    vm: MersalViewModel,
    deviceId: String,
    picker: FilePicker,
    onBack: (() -> Unit)?,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    val devices by vm.devices.collectAsState()
    val all by vm.entries.collectAsState()
    val sends by vm.sendStatus.collectAsState()
    val device = devices.firstOrNull { it.deviceId == deviceId }
    val entries = remember(all, deviceId) { all.filter { it.deviceId == deviceId }.asReversed() }
    // The oldest file send still going gets this device's oldest running progress.
    val progressFor = remember(entries, sends) {
        val running = entries.lastOrNull { it.delivery == Delivery.Sending && it.content is EntryContent.Files }
        val percent = sends.firstOrNull { it.deviceId == deviceId }?.percent
        if (running == null) emptyMap() else mapOf(running.id to percent)
    }
    val canSend = device != null && device.paired && device.nearby
    val c = mersalColors

    Column(modifier.fillMaxSize().background(c.background).imePadding()) {
        ThreadHeader(device, deviceId, onBack, wide, canSend, vm, picker)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (entries.isEmpty()) {
                Text(
                    LocalStrings.current.threadEmpty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(Spacing.xl),
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    items(entries, key = { it.id }) { e ->
                        Bubble(e, vm, progress = progressFor[e.id], hasProgress = e.id in progressFor, Modifier.animateItem())
                    }
                }
            }
        }
        when {
            canSend -> Composer(onAttach = { vm.sendFiles(deviceId, picker) }, onSend = { vm.sendText(deviceId, it) })
            device != null && !device.paired -> Notice(
                LocalStrings.current.pairToSend(device.name),
                action = if (device.nearby) LocalStrings.current.pair else null,
                onAction = { vm.controller.pair(deviceId) },
            )
            else -> Notice(LocalStrings.current.notNearbyToSend)
        }
    }
}

@Composable
private fun ThreadHeader(
    device: DeviceSummary?,
    deviceId: String,
    onBack: (() -> Unit)?,
    wide: Boolean,
    canSend: Boolean,
    vm: MersalViewModel,
    picker: FilePicker,
) {
    val c = mersalColors
    val s = LocalStrings.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.surface)
            .padding(start = if (onBack != null) Spacing.xs else Spacing.lg, end = Spacing.sm, top = Spacing.sm, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp).semantics { contentDescription = s.back }) {
                LineIcon(MersalIcon.Back, c.onBackground, Modifier.size(22.dp))
            }
            Spacer(Modifier.width(Spacing.xs))
        }
        DeviceAvatar(device?.platform, online = device?.nearby)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(
                s.standalone(displaySafe(device?.name ?: deviceId, 40)),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = c.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (device != null) {
                Text(status(device, s), style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1)
            }
        }
        if (wide && canSend) {
            PrimaryButton(onClick = { vm.sendFiles(deviceId, picker) }) { Text(s.sendFilesTitle) }
            Spacer(Modifier.width(Spacing.xs))
        }
        if (device != null && (device.paired || device.nearby)) {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(44.dp).semantics { contentDescription = s.deviceOptions }) {
                    LineIcon(MersalIcon.More, c.muted, Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (device.paired) {
                        DropdownMenuItem(text = { Text(s.unpair) }, onClick = { menu = false; vm.controller.unpair(deviceId) })
                    } else {
                        DropdownMenuItem(text = { Text(s.pair) }, onClick = { menu = false; vm.controller.pair(deviceId) })
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
}

@Composable
private fun Bubble(e: ThreadEntry, vm: MersalViewModel, progress: Int?, hasProgress: Boolean, modifier: Modifier) {
    val c = mersalColors
    val out = e.direction == Direction.Out
    val side = if (out) Alignment.CenterEnd else Alignment.CenterStart
    Box(modifier.fillMaxWidth(), contentAlignment = side) {
        // At most 82% of the row, so the side it came from stays clear; files fill that, text hugs.
        Box(Modifier.fillMaxWidth(0.82f), contentAlignment = side) {
        Column(
            Modifier
                .widthIn(max = Spacing.bubbleMaxWidth)
                .then(if (e.content is EntryContent.Files) Modifier.fillMaxWidth() else Modifier)
                .clip(if (out) MersalShapes.bubbleOut else MersalShapes.bubbleIn)
                .background(if (out) c.bubbleOut else c.surface)
                .then(if (out) Modifier else Modifier.border(1.dp, c.divider, MersalShapes.bubbleIn))
                .padding(horizontal = Spacing.md, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            when (val content = e.content) {
                is EntryContent.Files -> FilesContent(content, out, vm)
                is EntryContent.Text -> SelectionContainer {
                    Text(
                        displaySafe(content.text, MAX_TEXT_CHARS),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (out) c.onBubbleOut else c.onBackground,
                    )
                }
                is EntryContent.Link -> LinkContent(content.url, out, vm)
            }
            if (hasProgress) {
                ProgressBar(
                    progress?.let { it.coerceIn(0, 100) / 100f },
                    fill = c.action,
                    track = c.mutedOnBubbleOut.copy(alpha = 0.25f),
                    height = 5.dp,
                )
            }
            Box(Modifier.align(if (out) Alignment.End else Alignment.Start)) { Footer(e, progress) }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesContent(content: EntryContent.Files, out: Boolean, vm: MersalViewModel) {
    val c = mersalColors
    val s = LocalStrings.current
    val shown = content.files.take(MAX_FILES_SHOWN)
    shown.forEach { f ->
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kind = fileKindOf(f.name)
                // The kinds' tints suit the page, not the outgoing bubble: there, one light teal.
                FileTile(kind, extensionLabel(f.name), tint = if (out) c.linkOnBubbleOut else kind.tint())
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        s.standalone(displayFileName(f.name, 60)),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (out) c.onBubbleOut else c.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        s.fileSize(f.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (out) c.mutedOnBubbleOut else c.muted,
                    )
                }
            }
            val path = f.path
            if (!out && path != null) {
                val actions = vm.fileActions(path).map { it.label to it.run } + (vm.revealFileLabel to { vm.revealFile(path) })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    actions.forEachIndexed { i, (label, run) ->
                        if (i == 0) TonalButton(onClick = run) { Text(label) } else QuietButton(onClick = run) { Text(label) }
                    }
                }
            }
        }
    }
    if (content.files.size > shown.size) {
        Text(
            s.andMore(content.files.size - shown.size),
            style = MaterialTheme.typography.bodySmall,
            color = if (out) c.mutedOnBubbleOut else c.muted,
        )
    }
}

@Composable
private fun LinkContent(url: String, out: Boolean, vm: MersalViewModel) {
    val c = mersalColors
    val s = LocalStrings.current
    val openable = vm.canOpen(url)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!out) {
            FileTile(FileKind.Link, "://", size = 36.dp)
            Spacer(Modifier.width(Spacing.sm))
        }
        Text(
            s.standalone(displaySafe(url, MAX_OPEN_URL)),
            style = MaterialTheme.typography.bodyLarge,
            color = if (out) c.linkOnBubbleOut else c.primary,
            textDecoration = if (openable) TextDecoration.Underline else null,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = if (openable) Modifier.clickable(role = Role.Button) { vm.openLink(url) } else Modifier,
        )
    }
}

@Composable
private fun Footer(e: ThreadEntry, progress: Int?) {
    val c = mersalColors
    val s = LocalStrings.current
    val out = e.direction == Direction.Out
    val time = s.standalone(formatTimeOfDay(e.atMillis))
    val (label, color) = when {
        !out && e.content is EntryContent.Text -> "${s.copiedToClipboard} · $time" to c.muted
        !out -> time to c.muted
        e.delivery == Delivery.Failed -> "$time · ${s.notDelivered}" to FailedOnBubble
        e.delivery == Delivery.Sending ->
            "$time · ${s.sendingShort}${progress?.let { " ⁦$it%⁩" } ?: ""}" to c.mutedOnBubbleOut
        else -> "$time · ${s.delivered}" to c.mutedOnBubbleOut
    }
    Text(label, style = MaterialTheme.typography.labelSmall, color = color)
}

/** A text field with Attach and Send. Enter sends on a hardware keyboard; Shift+Enter adds a line. */
@Composable
private fun Composer(onAttach: () -> Unit, onSend: (String) -> Unit) {
    val c = mersalColors
    val s = LocalStrings.current
    var text by rememberSaveable { mutableStateOf("") }
    fun send() {
        if (text.isBlank()) return
        onSend(text)
        text = ""
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
    Row(
        Modifier.fillMaxWidth().background(c.surface).padding(horizontal = Spacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        IconButton(
            onClick = onAttach,
            modifier = Modifier
                .size(48.dp)
                .border(1.dp, c.outline, MersalShapes.button)
                .semantics { contentDescription = s.attachFiles },
        ) {
            LineIcon(MersalIcon.Attach, c.onBackground, Modifier.size(20.dp))
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(MAX_TEXT_CHARS + 1) },
            placeholder = { Text(s.messagePlaceholder, color = c.muted) },
            maxLines = 4,
            shape = MersalShapes.button,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedBorderColor = c.outline,
                focusedBorderColor = c.primary,
                unfocusedContainerColor = c.background,
                focusedContainerColor = c.background,
            ),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .onPreviewKeyEvent {
                    if (it.key == Key.Enter && it.type == KeyEventType.KeyDown && !it.isShiftPressed) {
                        send()
                        true
                    } else {
                        false
                    }
                },
        )
        IconButton(
            onClick = { send() },
            enabled = text.isNotBlank(),
            modifier = Modifier
                .size(48.dp)
                .clip(MersalShapes.button)
                .background(if (text.isNotBlank()) c.action else c.surfaceElevated)
                .semantics { contentDescription = s.send },
        ) {
            LineIcon(MersalIcon.Send, if (text.isNotBlank()) c.onAction else c.muted, Modifier.size(20.dp))
        }
    }
}

/** Shown in place of the composer when this device can't send to the other. */
@Composable
private fun Notice(text: String, action: String? = null, onAction: () -> Unit = {}) {
    val c = mersalColors
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
    Row(
        Modifier.fillMaxWidth().background(c.surface).padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.weight(1f))
        if (action != null) PrimaryButton(onClick = onAction) { Text(action) }
    }
}

/** Shown in the thread pane of the two-pane layout while no device is open. */
@Composable
fun NoThread(modifier: Modifier = Modifier) {
    val c = mersalColors
    Column(
        modifier.fillMaxSize().background(c.background),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        com.aslan.mersal.ui.components.RadarPulse(size = 120.dp)
        Spacer(Modifier.size(Spacing.lg))
        Text(LocalStrings.current.chooseDevice, style = MaterialTheme.typography.titleMedium, color = c.muted)
    }
}
