package com.aslan.mersal.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.aslan.mersal.node.IncomingPrompt
import com.aslan.mersal.node.PairingPrompt
import com.aslan.mersal.protocol.ItemKind
import com.aslan.mersal.protocol.OfferItem
import com.aslan.mersal.ui.components.FileKind
import com.aslan.mersal.ui.components.FileTile
import com.aslan.mersal.ui.components.GradientButton
import com.aslan.mersal.ui.components.extensionLabel
import com.aslan.mersal.ui.components.fileKindOf
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

@Composable
fun PairingDialog(prompt: PairingPrompt) {
    val colors = mersalColors
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = { Text("Pair with ${displaySafe(prompt.peerName, 40)}", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                if (prompt.replacesExisting) {
                    Callout(
                        "This will replace your existing pairing with ${displaySafe(prompt.peerName, 40)}",
                        colors.error,
                    )
                }
                Text("Check that this code matches on the other device:", color = colors.muted)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(MersalShapes.card)
                        .background(colors.accent.copy(alpha = 0.12f))
                        .border(1.dp, colors.accent.copy(alpha = 0.35f), MersalShapes.card)
                        .padding(vertical = Spacing.xl),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        prompt.code,
                        style = MaterialTheme.typography.displayMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.3.em,
                        ),
                        color = colors.accent,
                    )
                }
            }
        },
        confirmButton = { GradientButton(onClick = { prompt.respond(true) }) { Text("Match") } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text("Cancel") } },
    )
}

@Composable
fun IncomingDialog(prompt: IncomingPrompt) {
    val colors = mersalColors
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = {
            val who = displaySafe(prompt.peerName, 40)
            Text(
                if (prompt.trusted) "$who wants to send" else "$who (Unknown device) wants to send",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (!prompt.trusted) {
                    Callout("This device is not paired. Its name is not verified.", colors.accent)
                }
                val count = prompt.items.size
                Text(
                    "$count item${if (count == 1) "" else "s"}, ${formatSize(totalSize(prompt.items))} in total",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onBackground,
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(MersalShapes.button)
                        .background(colors.surfaceElevated)
                        .padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    prompt.items.take(10).forEach { item ->
                        val label = when (item.kind) {
                            ItemKind.file -> "${displayFileName(item.name, 60)} (${formatSize(item.size)})"
                            ItemKind.text -> "Text: " + displaySafe(item.text ?: item.name, 60)
                            ItemKind.link -> "Link: " + displaySafe(item.text ?: item.name, 60)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when (item.kind) {
                                ItemKind.file -> FileTile(fileKindOf(item.name), extensionLabel(item.name), size = 32.dp)
                                ItemKind.text -> FileTile(FileKind.Text, "Aa", size = 32.dp)
                                ItemKind.link -> FileTile(FileKind.Link, "://", size = 32.dp)
                            }
                            Spacer(Modifier.width(Spacing.md))
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.onBackground)
                        }
                    }
                    if (prompt.items.size > 10) {
                        Text("and ${prompt.items.size - 10} more", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                }
            }
        },
        confirmButton = { GradientButton(onClick = { prompt.respond(true) }) { Text("Accept") } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text("Decline") } },
    )
}

@Composable
fun SendTextDialog(onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val colors = mersalColors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = { Text("Send text", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_TEXT_CHARS) },
                shape = MersalShapes.button,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = colors.outline,
                    focusedBorderColor = colors.primary,
                    unfocusedContainerColor = colors.surfaceElevated.copy(alpha = 0.5f),
                    focusedContainerColor = colors.surfaceElevated.copy(alpha = 0.5f),
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
            )
        },
        confirmButton = {
            GradientButton(onClick = { onSend(text); onDismiss() }, enabled = text.isNotBlank()) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A tinted note inside a dialog. */
@Composable
private fun Callout(text: String, tint: Color) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = tint,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(tint.copy(alpha = 0.12f))
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
    )
}

/** Sum of the declared sizes, saturating instead of overflowing on absurd peer-claimed values. */
private fun totalSize(items: List<OfferItem>): Long =
    items.fold(0L) { acc, item -> if (acc > Long.MAX_VALUE - item.size) Long.MAX_VALUE else acc + item.size }

fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}
