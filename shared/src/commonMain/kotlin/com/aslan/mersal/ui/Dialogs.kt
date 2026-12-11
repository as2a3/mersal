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
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.aslan.mersal.i18n.LocalStrings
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
    val s = LocalStrings.current
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = { Text(s.pairWith(prompt.peerName), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                if (prompt.replacesExisting) {
                    Callout(
                        s.replacesPairing(prompt.peerName),
                        colors.error,
                    )
                }
                Text(s.checkCode, color = colors.muted)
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
                            // Read in the same order on both devices, whatever the UI language.
                            textDirection = TextDirection.Ltr,
                        ),
                        color = colors.accent,
                    )
                }
            }
        },
        confirmButton = { GradientButton(onClick = { prompt.respond(true) }) { Text(s.match) } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text(s.cancel) } },
    )
}

@Composable
fun IncomingDialog(prompt: IncomingPrompt) {
    val colors = mersalColors
    val s = LocalStrings.current
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = {
            Text(
                s.wantsToSend(prompt.peerName, prompt.trusted),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (!prompt.trusted) {
                    Callout(s.unpairedWarning, colors.accent)
                }
                Text(
                    s.offerSummary(prompt.items.size, totalSize(prompt.items)),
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
                            ItemKind.file -> s.fileWithSize(item.name, item.size)
                            ItemKind.text -> s.textItem(item.text ?: item.name)
                            ItemKind.link -> s.linkItem(item.text ?: item.name)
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
                        Text(s.andMore(prompt.items.size - 10), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                }
            }
        },
        confirmButton = { GradientButton(onClick = { prompt.respond(true) }) { Text(s.accept) } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text(s.decline) } },
    )
}

@Composable
fun SendTextDialog(onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val colors = mersalColors
    val s = LocalStrings.current
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = { Text(s.sendText, style = MaterialTheme.typography.titleLarge) },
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
            GradientButton(onClick = { onSend(text); onDismiss() }, enabled = text.isNotBlank()) { Text(s.send) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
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

