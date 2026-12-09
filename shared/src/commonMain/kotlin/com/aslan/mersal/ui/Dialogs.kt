package com.aslan.mersal.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aslan.mersal.node.IncomingPrompt
import com.aslan.mersal.node.PairingPrompt
import com.aslan.mersal.protocol.ItemKind
import com.aslan.mersal.protocol.OfferItem

@Composable
fun PairingDialog(prompt: PairingPrompt) {
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        title = { Text("Pair with ${displaySafe(prompt.peerName, 40)}") },
        text = {
            Column {
                if (prompt.replacesExisting) {
                    Text(
                        "This will replace your existing pairing with ${displaySafe(prompt.peerName, 40)}",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text("Check that this code matches on the other device:")
                Text(prompt.code, style = MaterialTheme.typography.displayMedium)
            }
        },
        confirmButton = { TextButton(onClick = { prompt.respond(true) }) { Text("Match") } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text("Cancel") } },
    )
}

@Composable
fun IncomingDialog(prompt: IncomingPrompt) {
    AlertDialog(
        onDismissRequest = { prompt.respond(false) },
        title = {
            val who = displaySafe(prompt.peerName, 40)
            Text(if (prompt.trusted) "$who wants to send" else "$who (Unknown device) wants to send")
        },
        text = {
            Column {
                if (!prompt.trusted) {
                    Text(
                        "This device is not paired. Its name is not verified.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val count = prompt.items.size
                Text("$count item${if (count == 1) "" else "s"}, ${formatSize(totalSize(prompt.items))} in total")
                prompt.items.take(10).forEach { item ->
                    val label = when (item.kind) {
                        ItemKind.file -> "${displayFileName(item.name, 60)} (${formatSize(item.size)})"
                        ItemKind.text -> "Text: " + displaySafe(item.text ?: item.name, 60)
                        ItemKind.link -> "Link: " + displaySafe(item.text ?: item.name, 60)
                    }
                    Text(label)
                }
                if (prompt.items.size > 10) Text("and ${prompt.items.size - 10} more")
            }
        },
        confirmButton = { TextButton(onClick = { prompt.respond(true) }) { Text("Accept") } },
        dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text("Decline") } },
    )
}

@Composable
fun SendTextDialog(onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send text") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_TEXT_CHARS) },
                modifier = Modifier.heightIn(min = 96.dp),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSend(text); onDismiss() }, enabled = text.isNotBlank()) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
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
