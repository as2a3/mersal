package com.aslan.mersal

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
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
import com.aslan.mersal.ui.HomeScreen
import com.aslan.mersal.ui.IncomingDialog
import com.aslan.mersal.ui.MersalViewModel
import com.aslan.mersal.ui.PairingDialog
import com.aslan.mersal.ui.SettingsScreen
import com.aslan.mersal.ui.theme.MersalTheme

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

    backHandler(settings) { settings = false }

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
                Box(Modifier.padding(inner)) {
                    if (settings) {
                        SettingsScreen(controller, onBack = { settings = false })
                    } else {
                        HomeScreen(vm, picker, onOpenSettings = { settings = true })
                    }
                }
            }
            pairing?.let { PairingDialog(it) }
            incoming?.let { IncomingDialog(it) }
        }
    }
}
