package com.aslan.mersal.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** The strings of the current UI language; provided by [Localized]. */
val LocalStrings = staticCompositionLocalOf<Strings> { EnglishStrings }

/**
 * Provides [LocalStrings] for [AppLocale]'s current language and lays [content] out right to left
 * for Arabic. A language change rebuilds [content], so every text (including those read from
 * outside composition, such as platform button labels) is worded again.
 */
@Composable
fun Localized(content: @Composable () -> Unit) {
    val language by AppLocale.language.collectAsState()
    val strings = stringsFor(language)
    CompositionLocalProvider(
        LocalStrings provides strings,
        LocalLayoutDirection provides if (strings.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        key(strings) { content() }
    }
}
