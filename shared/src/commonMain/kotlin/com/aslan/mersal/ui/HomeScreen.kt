package com.aslan.mersal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import androidx.compose.runtime.collectAsState

@Composable
fun HomeScreen(vm: MersalViewModel, picker: FilePicker, onOpenSettings: () -> Unit) {
    val c = vm.controller
    val name by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    val nearby by c.nearby.collectAsState()
    val received by vm.received.collectAsState()
    val sending by vm.sendStatus.collectAsState()
    var textTarget by remember { mutableStateOf<NearbyDevice?>(null) }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(displaySafe(name, 64), style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (policy == ReceivePolicy.ASK) "Receiving: ask me" else "Receiving: only my devices",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = onOpenSettings) { Text("Settings") }
        }
        sending.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text("Nearby", style = MaterialTheme.typography.titleMedium)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (nearby.isEmpty()) item { Text("No devices found yet") }
            items(nearby, key = { it.deviceId }) { d ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(displaySafe(d.name, 40), style = MaterialTheme.typography.titleSmall)
                        Text("${displaySafe(d.platform, 20)} · ${if (d.paired) "Paired" else "New"}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (d.paired) {
                                Button(onClick = { vm.sendFiles(d.deviceId, picker) }) { Text("Send file") }
                                Button(onClick = { textTarget = d }) { Text("Send text") }
                                OutlinedButton(onClick = { c.unpair(d.deviceId) }) { Text("Unpair") }
                            } else {
                                Button(onClick = { c.pair(d.deviceId) }) { Text("Pair") }
                            }
                        }
                    }
                }
            }
            item { Text("Received", style = MaterialTheme.typography.titleMedium) }
            if (received.isEmpty()) item { Text("Nothing received yet") }
            items(received) { r -> ReceivedRow(r, vm) }
        }
    }
    textTarget?.let { d ->
        SendTextDialog(onSend = { vm.sendText(d.deviceId, it) }, onDismiss = { textTarget = null })
    }
}

@Composable
private fun ReceivedRow(item: ReceivedItem, vm: MersalViewModel) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        when (item) {
            is ReceivedItem.File -> {
                Text(
                    "${displayFileName(item.name, 60)} (${formatSize(item.size)})\n${displayFileName(item.path, 120)}",
                    Modifier.weight(1f),
                )
                Row {
                    vm.fileActions(item.path).forEach { a -> TextButton(onClick = a.run) { Text(a.label) } }
                    TextButton(onClick = { vm.revealFile(item.path) }) { Text(vm.revealFileLabel) }
                }
            }
            is ReceivedItem.Text -> Text("Copied: " + displaySafe(item.text, 80))
            is ReceivedItem.Link -> {
                Text(displaySafe(item.url, MAX_OPEN_URL))
                if (vm.canOpen(item.url)) TextButton(onClick = { vm.openLink(item.url) }) { Text("Open") }
            }
        }
    }
}
