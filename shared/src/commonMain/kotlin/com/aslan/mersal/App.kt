package com.aslan.mersal

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.aslan.mersal.i18n.Localized
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.ui.DeviceList
import com.aslan.mersal.ui.NoThread
import com.aslan.mersal.ui.ThreadView
import com.aslan.mersal.ui.IncomingDialog
import com.aslan.mersal.ui.MersalViewModel
import com.aslan.mersal.ui.PairingDialog
import com.aslan.mersal.ui.SettingsScreen
import com.aslan.mersal.ui.theme.MersalTheme
import com.aslan.mersal.ui.theme.Spacing

@Composable
fun App(
    vm: MersalViewModel,
    picker: FilePicker,
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    val controller = vm.controller
    var settings by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.messages.collectAsState()
    val info by vm.info.collectAsState()
    val pairing by controller.pairingPrompt.collectAsState()
    val incoming by controller.incomingPrompt.collectAsState()

    val selected by vm.selected.collectAsState()

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.dismissMessage()
        }
    }

    LaunchedEffect(info) {
        info?.let {
            snackbar.showSnackbar(it)
            vm.dismissInfo()
        }
    }

    Localized {
        MersalTheme {
            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { inner ->
                BoxWithConstraints(Modifier.padding(inner)) {
                    val wide = maxWidth >= Spacing.twoPaneMinWidth
                    // Back closes settings, then (on a phone, where it covers the list) the open thread.
                    backHandler(settings || (!wide && selected != null)) {
                        if (settings) settings = false else vm.select(null)
                    }
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            DeviceList(
                                vm,
                                sidebar = true,
                                onOpen = { settings = false; vm.select(it) },
                                onOpenSettings = { settings = true },
                                selected = selected.takeUnless { settings },
                                modifier = Modifier.width(Spacing.sidebarWidth),
                            )
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                val open = selected
                                when {
                                    settings -> SettingsScreen(controller, onBack = { settings = false })
                                    open != null -> ThreadView(vm, open, picker, onBack = null, wide = true)
                                    else -> NoThread()
                                }
                            }
                        }
                    } else {
                        val open = selected
                        when {
                            settings -> SettingsScreen(controller, onBack = { settings = false })
                            open != null -> ThreadView(vm, open, picker, onBack = { vm.select(null) }, wide = false)
                            else -> DeviceList(vm, sidebar = false, onOpen = vm::select, onOpenSettings = { settings = true })
                        }
                    }
                }
            }
            pairing?.let { PairingDialog(it) }
            incoming?.let { IncomingDialog(it) }
        }
    }
}
