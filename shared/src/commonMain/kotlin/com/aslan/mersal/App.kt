package com.aslan.mersal

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aslan.mersal.i18n.Localized
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.ui.DeviceList
import com.aslan.mersal.ui.NoThread
import com.aslan.mersal.ui.AppOnboarding
import com.aslan.mersal.ui.Onboarding
import com.aslan.mersal.ui.ThreadView
import com.aslan.mersal.ui.IncomingDialog
import com.aslan.mersal.ui.MersalViewModel
import com.aslan.mersal.ui.PairingDialog
import com.aslan.mersal.ui.SettingsScreen
import com.aslan.mersal.ui.Splash
import com.aslan.mersal.ui.CalmHome
import com.aslan.mersal.ui.OrbitHome
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.platform.NoSaveFolder
import com.aslan.mersal.platform.SaveFolder
import com.aslan.mersal.ui.theme.HomeStyle
import com.aslan.mersal.ui.theme.MersalTheme
import com.aslan.mersal.ui.theme.ThemeMode
import com.aslan.mersal.ui.theme.mersalColors
import com.aslan.mersal.ui.theme.Spacing
import com.aslan.mersal.ui.theme.SystemBarsAppearance

@Composable
fun App(
    vm: MersalViewModel,
    picker: FilePicker,
    saveFolder: SaveFolder = NoSaveFolder,
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    val controller = vm.controller
    var settings by remember { mutableStateOf(false) }
    // Once per launch: kept across rotation (saved) and language changes (outside Localized).
    var splash by rememberSaveable { mutableStateOf(true) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.messages.collectAsState()
    val info by vm.info.collectAsState()
    val pairing by controller.pairingPrompt.collectAsState()
    val incoming by controller.incomingPrompt.collectAsState()

    val selected by vm.selected.collectAsState()
    val onboarded by AppOnboarding.seen.collectAsState()
    val appearance by AppAppearance.current.collectAsState()
    val dark = when (appearance.mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    SystemBarsAppearance(dark)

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
        MersalTheme(dark) {
            Box(Modifier.fillMaxSize()) {
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { inner ->
                    BoxWithConstraints(Modifier.padding(inner).consumeWindowInsets(inner)) {
                        val wide = maxWidth >= Spacing.twoPaneMinWidth
                        // Back closes settings, then (on a phone, where it covers the list) the open thread.
                        backHandler(settings || (!wide && selected != null)) {
                            if (settings) settings = false else vm.select(null)
                        }
                        if (wide) {
                            Row(Modifier.fillMaxSize()) {
                                Home(
                                    appearance.style,
                                    vm,
                                    picker,
                                    wide = true,
                                    onOpen = { settings = false; vm.select(it) },
                                    onOpenSettings = { settings = true },
                                    selected = selected.takeUnless { settings },
                                )
                                Box(Modifier.weight(1f).fillMaxHeight()) {
                                    val open = selected
                                    when {
                                        settings -> SettingsScreen(controller, saveFolder, onBack = { settings = false })
                                        open != null -> ThreadView(vm, open, picker, onBack = null, wide = true)
                                        else -> NoThread()
                                    }
                                }
                            }
                        } else {
                            val open = selected
                            when {
                                settings -> SettingsScreen(controller, saveFolder, onBack = { settings = false })
                                open != null -> ThreadView(vm, open, picker, onBack = { vm.select(null) }, wide = false)
                                else -> Home(appearance.style, vm, picker, wide = false, onOpen = vm::select, onOpenSettings = { settings = true })
                            }
                        }
                    }
                }
                pairing?.let { PairingDialog(it) }
                incoming?.let { IncomingDialog(it) }
                // First launch only: the intro, under the splash until it fades.
                if (!onboarded) Onboarding(onDone = AppOnboarding::finish, backHandler = backHandler)
                if (splash) Splash(onFinished = { splash = false })
            }
        }
    }
}

/**
 * The home screen in [style]: the whole screen on a phone; on a wide window, the pane beside the
 * open thread (the Threads list as a dark sidebar, Orbit and Calm in a wider pane).
 */
@Composable
private fun Home(
    style: HomeStyle,
    vm: MersalViewModel,
    picker: FilePicker,
    wide: Boolean,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
    selected: String? = null,
) {
    val pane = if (!wide) Modifier else if (style == HomeStyle.Threads) Modifier.width(Spacing.sidebarWidth) else Modifier.width(Spacing.homePaneWidth)
    Row(pane.fillMaxHeight()) {
        val content = if (wide && style != HomeStyle.Threads) Modifier.weight(1f) else Modifier
        when (style) {
            HomeStyle.Threads -> DeviceList(vm, sidebar = wide, onOpen = onOpen, onOpenSettings = onOpenSettings, selected = selected)
            HomeStyle.Orbit -> OrbitHome(vm, onOpen, onOpenSettings, content, selected = selected)
            HomeStyle.Calm -> CalmHome(vm, picker, onOpen, onOpenSettings, content)
        }
        if (wide && style != HomeStyle.Threads) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(mersalColors.divider))
        }
    }
}
