package com.aslan.mersal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.ui.components.GradientButton
import com.aslan.mersal.ui.components.MersalCard
import com.aslan.mersal.ui.components.ScreenContainer
import com.aslan.mersal.ui.components.SectionHeader
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

@Composable
fun SettingsScreen(c: NodeController, onBack: () -> Unit) {
    val current by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    var name by remember(current) { mutableStateOf(current) }
    val colors = mersalColors
    ScreenContainer {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(top = Spacing.sm, bottom = Spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            TextButton(onClick = onBack, shape = MersalShapes.button) {
                Text("‹", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = Spacing.xs))
                Text("Back", style = MaterialTheme.typography.labelLarge)
            }
            Text(
                "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                modifier = Modifier.padding(horizontal = Spacing.xs),
            )
            MersalCard(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(64) },
                    label = { Text("Device name") },
                    singleLine = false,
                    shape = MersalShapes.button,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = colors.outline,
                        focusedBorderColor = colors.primary,
                        unfocusedContainerColor = colors.surfaceElevated.copy(alpha = 0.5f),
                        focusedContainerColor = colors.surfaceElevated.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.size(Spacing.md))
                GradientButton(onClick = { c.setName(name) }, enabled = name.isNotBlank()) { Text("Save name") }
            }
            SectionHeader("Who can send to this device", Modifier.padding(top = Spacing.sm, start = Spacing.xs))
            MersalCard(Modifier.fillMaxWidth().selectableGroup(), padding = PaddingValues(Spacing.sm)) {
                listOf(
                    ReceivePolicy.ASK to "Ask me for unknown devices",
                    ReceivePolicy.ONLY_MY_DEVICES to "Only my paired devices",
                ).forEach { (p, label) ->
                    val selected = policy == p
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MersalShapes.button)
                            .background(if (selected) colors.primary.copy(alpha = 0.10f) else colors.surface)
                            .then(
                                if (selected) Modifier.border(1.dp, colors.primary.copy(alpha = 0.35f), MersalShapes.button)
                                else Modifier,
                            )
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { c.setPolicy(p) })
                            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = { c.setPolicy(p) },
                            colors = RadioButtonDefaults.colors(selectedColor = colors.primary, unselectedColor = colors.muted),
                        )
                        Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
                    }
                }
            }
        }
    }
}
