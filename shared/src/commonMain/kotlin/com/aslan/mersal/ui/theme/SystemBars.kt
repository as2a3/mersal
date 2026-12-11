package com.aslan.mersal.ui.theme

import androidx.compose.runtime.Composable

/**
 * Makes the system's status bar (and, where there is one, navigation bar) icons follow the app's
 * theme, [dark] or light, rather than the system's: the app can be light while the system is dark.
 */
@Composable
expect fun SystemBarsAppearance(dark: Boolean)
