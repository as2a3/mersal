package com.aslan.mersal.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aslan.mersal.getPlatform
import com.aslan.mersal.i18n.AppLanguage
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.platform.SaveFolder
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.ui.components.DeviceAvatar
import com.aslan.mersal.ui.components.MersalCard
import com.aslan.mersal.ui.components.PrimaryButton
import com.aslan.mersal.ui.components.ScreenContainer
import com.aslan.mersal.ui.components.SectionHeader
import com.aslan.mersal.ui.components.TonalButton
import com.aslan.mersal.ui.theme.MersalShapes
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.mersalColors

@Composable
fun SettingsScreen(c: NodeController, saveFolder: SaveFolder, onBack: () -> Unit) {
    val name by c.localName.collectAsState()
    val policy by c.policy.collectAsState()
    val language by AppLocale.language.collectAsState()
    var editing by remember { mutableStateOf(false) }
    val s = LocalStrings.current
    ScreenContainer {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(top = Spacing.sm, bottom = Spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            TitleBar(onBack)
            DeviceCard(name, onEdit = { editing = true })
            SectionHeader(s.receiving, Modifier.padding(start = Spacing.xs))
            MersalCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                SwitchRow(
                    title = s.onlyMyDevices,
                    hint = s.onlyMyDevicesHint,
                    checked = policy == ReceivePolicy.ONLY_MY_DEVICES,
                    onChange = { c.setPolicy(if (it) ReceivePolicy.ONLY_MY_DEVICES else ReceivePolicy.ASK) },
                )
                HorizontalDivider(color = mersalColors.divider)
                FolderRow(saveFolder)
            }
            AppearanceSection()
            LanguageRow(language)
        }
    }
    if (editing) NameDialog(name, onSave = { c.setName(it); editing = false }, onDismiss = { editing = false })
}

/** Back (pointing right in a right-to-left layout) and the screen's title on one line. */
@Composable
private fun TitleBar(onBack: () -> Unit) {
    val colors = mersalColors
    val s = LocalStrings.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(44.dp)
                .clip(MersalShapes.button)
                .clickable(role = Role.Button, onClickLabel = s.back, onClick = onBack)
                .semantics { contentDescription = s.back },
            contentAlignment = Alignment.Center,
        ) {
            BackChevron(Modifier.size(22.dp), colors.primary, pointsRight = s.isRtl)
        }
        Text(s.settings, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = colors.onBackground)
    }
}

/** This device: its glyph, its name as others see it, and a pencil to rename it. */
@Composable
private fun DeviceCard(name: String, onEdit: () -> Unit) {
    val colors = mersalColors
    val s = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MersalShapes.card)
            .background(colors.surfaceElevated)
            .border(1.dp, colors.divider, MersalShapes.card)
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        DeviceAvatar(getPlatform().name.substringBefore(' '), size = 52.dp)
        Column(Modifier.weight(1f)) {
            Text(
                displaySafe(name, 64),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(s.seenAsHint, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(MersalShapes.button)
                .background(colors.surface)
                .border(1.dp, colors.outline, MersalShapes.button)
                .clickable(role = Role.Button, onClick = onEdit)
                .semantics { contentDescription = s.editName },
            contentAlignment = Alignment.Center,
        ) {
            PencilGlyph(Modifier.size(18.dp), colors.onBackground)
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = mersalColors
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
        Switch(
            checked = checked,
            onCheckedChange = null, // The whole row toggles.
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.action,
                checkedThumbColor = colors.onAction,
                uncheckedTrackColor = colors.surfaceElevated,
                uncheckedBorderColor = colors.outline,
                uncheckedThumbColor = colors.muted,
            ),
        )
    }
}

/** Where received files go, with Change on the same line and Reset under the name once a folder was chosen. */
@Composable
private fun FolderRow(saveFolder: SaveFolder) {
    val state by saveFolder.state.collectAsState()
    val colors = mersalColors
    val s = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        FolderGlyph(Modifier.size(22.dp), colors.primary)
        Column(Modifier.weight(1f)) {
            Text(
                state.customName?.let { displaySafe(it, 200) } ?: saveFolder.defaultLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            if (!state.isDefault) {
                Text(
                    s.resetFolder,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier
                        .clip(MersalShapes.button)
                        .clickable(role = Role.Button, onClick = saveFolder::reset)
                        .padding(vertical = Spacing.xs),
                )
            }
        }
        TonalButton(onClick = saveFolder::choose) { Text(s.changeFolder) }
    }
}

/** The language as chips on the same line as its label (they wrap only on very narrow screens). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageRow(language: AppLanguage) {
    val colors = mersalColors
    val s = LocalStrings.current
    MersalCard(Modifier.fillMaxWidth(), padding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Text(s.language, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
            FlowRow(
                Modifier.weight(1f).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                listOf(
                    AppLanguage.System to s.languageAuto,
                    // Each language is named in itself, so it can be found from either.
                    AppLanguage.English to "English",
                    AppLanguage.Arabic to "العربية",
                ).forEach { (l, label) -> Chip(label, selected = language == l, onClick = { AppLocale.set(l) }) }
            }
        }
    }
}

@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = mersalColors
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(MersalShapes.pill)
            .background(if (selected) colors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else colors.outline, MersalShapes.pill)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.onBackground else colors.muted,
        )
    }
}

@Composable
private fun NameDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = mersalColors
    val s = LocalStrings.current
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MersalShapes.dialog,
        containerColor = colors.surface,
        title = { Text(s.editName, style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(64) },
                label = { Text(s.deviceName) },
                singleLine = true,
                shape = MersalShapes.button,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = colors.outline,
                    focusedBorderColor = colors.primary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            PrimaryButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text(s.saveName) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = MersalShapes.button) { Text(s.cancel, color = colors.muted) }
        },
    )
}

/** Drawn, not a "‹" character: bidi mirroring would flip that in a right-to-left layout. */
@Composable
private fun BackChevron(modifier: Modifier, color: Color, pointsRight: Boolean) {
    Canvas(modifier) {
        val w = size.width
        val (tip, tail) = if (pointsRight) 0.66f to 0.34f else 0.34f to 0.66f
        val path = Path().apply {
            moveTo(w * tail, w * 0.2f)
            lineTo(w * tip, w * 0.5f)
            lineTo(w * tail, w * 0.8f)
        }
        drawPath(path, color, style = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun PencilGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width
        val stroke = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path().apply {
            moveTo(w * 0.16f, w * 0.84f)
            lineTo(w * 0.16f, w * 0.66f)
            lineTo(w * 0.66f, w * 0.16f)
            lineTo(w * 0.84f, w * 0.34f)
            lineTo(w * 0.34f, w * 0.84f)
            close()
        }
        drawPath(path, color, style = stroke)
    }
}

@Composable
private fun FolderGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width
        val stroke = Stroke(w * 0.09f, join = StrokeJoin.Round)
        val path = Path().apply {
            moveTo(w * 0.1f, w * 0.22f)
            lineTo(w * 0.4f, w * 0.22f)
            lineTo(w * 0.5f, w * 0.32f)
            lineTo(w * 0.9f, w * 0.32f)
            lineTo(w * 0.9f, w * 0.8f)
            lineTo(w * 0.1f, w * 0.8f)
            close()
        }
        drawPath(path, color, style = stroke)
    }
}
