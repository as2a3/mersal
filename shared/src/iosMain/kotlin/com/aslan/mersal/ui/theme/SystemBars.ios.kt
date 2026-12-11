package com.aslan.mersal.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.uikit.LocalUIViewController
import platform.UIKit.UIUserInterfaceStyle

/**
 * The window takes the app's style, so the status bar (and system sheets such as the document
 * picker) match the app's theme instead of the system's.
 */
@Composable
actual fun SystemBarsAppearance(dark: Boolean) {
    val controller = LocalUIViewController.current
    SideEffect {
        val style = if (dark) UIUserInterfaceStyle.UIUserInterfaceStyleDark else UIUserInterfaceStyle.UIUserInterfaceStyleLight
        controller.overrideUserInterfaceStyle = style
        controller.view.window?.overrideUserInterfaceStyle = style
    }
}
