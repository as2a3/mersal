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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aslan.mersal.i18n.AppLanguage
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.platform.SaveFolder
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.ui.components.PrimaryButton
import com.aslan.mersal.ui.components.MersalCard
import com.aslan.mersal.ui.components.ScreenContainer
import com.aslan.mersal.ui.components.SectionHeader
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

@Composable
fun SettingsScreen(c: NodeController, saveFolder: SaveFolder, onBack: () -> Unit) {
    val current by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    var name by remember(current) { mutableStateOf(current) }
    val language by AppLocale.language.collectAsState()
    val colors = mersalColors
    val s = LocalStrings.current
    ScreenContainer {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(top = Spacing.sm, bottom = Spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            TextButton(onClick = onBack, shape = MersalShapes.button) {
                // Points back: left in a left-to-right layout, right in a right-to-left one.
                Text(if (s.isRtl) "›" else "‹", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = Spacing.xs))
                Text(s.back, style = MaterialTheme.typography.labelLarge)
            }
            Text(
                s.settings,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                modifier = Modifier.padding(horizontal = Spacing.xs),
            )
            MersalCard(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(64) },
                    label = { Text(s.deviceName) },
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
                PrimaryButton(onClick = { c.setName(name) }, enabled = name.isNotBlank()) { Text(s.saveName) }
            }
            SectionHeader(s.whoCanSend, Modifier.padding(top = Spacing.sm, start = Spacing.xs))
            MersalCard(Modifier.fillMaxWidth().selectableGroup(), padding = PaddingValues(Spacing.sm)) {
                listOf(
                    ReceivePolicy.ASK to s.policyAsk,
                    ReceivePolicy.ONLY_MY_DEVICES to s.policyOnlyMine,
                ).forEach { (p, label) ->
                    ChoiceRow(label, selected = policy == p, onClick = { c.setPolicy(p) })
                }
            }
            ReceivedFilesSection(saveFolder)
            AppearanceSection()
            SectionHeader(s.language, Modifier.padding(top = Spacing.sm, start = Spacing.xs))
            MersalCard(Modifier.fillMaxWidth().selectableGroup(), padding = PaddingValues(Spacing.sm)) {
                listOf(
                    AppLanguage.System to s.languageSystem,
                    // Each language is named in itself, so it can be found from either.
                    AppLanguage.English to "English",
                    AppLanguage.Arabic to "العربية",
                ).forEach { (l, label) ->
                    ChoiceRow(label, selected = language == l, onClick = { AppLocale.set(l) })
                }
            }
        }
    }
}

/** Where received files go, with Change and (when a folder was chosen) Reset to default. */
@Composable
private fun ReceivedFilesSection(saveFolder: SaveFolder) {
    val state by saveFolder.state.collectAsState()
    val colors = mersalColors
    val s = LocalStrings.current
    SectionHeader(s.receivedFiles, Modifier.padding(top = Spacing.sm, start = Spacing.xs))
    MersalCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("📁", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = Spacing.sm))
            Text(
                state.customName?.let { displaySafe(it, 200) } ?: saveFolder.defaultLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        Spacer(Modifier.size(Spacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(onClick = saveFolder::choose) { Text(s.changeFolder) }
            if (!state.isDefault) {
                TextButton(onClick = saveFolder::reset, shape = MersalShapes.button, modifier = Modifier.padding(start = Spacing.sm)) {
                    Text(s.resetFolder, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                }
            }
        }
    }
}

/** A radio-button row in a [selectableGroup] card. */
@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = mersalColors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.button)
            .background(if (selected) colors.primary.copy(alpha = 0.10f) else colors.surface)
            .then(
                if (selected) Modifier.border(1.dp, colors.primary.copy(alpha = 0.35f), MersalShapes.button)
                else Modifier,
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = colors.primary, unselectedColor = colors.muted),
        )
        Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
    }
}
