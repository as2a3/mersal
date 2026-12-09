package com.aslan.mersal.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.transfer.ReceivePolicy

@Composable
fun SettingsScreen(c: NodeController, onBack: () -> Unit) {
    val current by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    var name by remember(current) { mutableStateOf(current) }
    Column(Modifier.padding(16.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        OutlinedTextField(value = name, onValueChange = { name = it.take(64) }, label = { Text("Device name") })
        Button(onClick = { c.setName(name) }, enabled = name.isNotBlank()) { Text("Save name") }
        Text("Who can send to this device")
        listOf(
            ReceivePolicy.ASK to "Ask me for unknown devices",
            ReceivePolicy.ONLY_MY_DEVICES to "Only my paired devices",
        ).forEach { (p, label) ->
            Row(Modifier.selectable(selected = policy == p, onClick = { c.setPolicy(p) })) {
                RadioButton(selected = policy == p, onClick = { c.setPolicy(p) })
                Text(label, Modifier.padding(top = 12.dp))
            }
        }
    }
}
