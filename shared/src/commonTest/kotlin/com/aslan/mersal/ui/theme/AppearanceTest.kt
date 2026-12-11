package com.aslan.mersal.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppearanceTest {
    @AfterTest
    fun reset() {
        AppAppearance.init(MemoryStore())
    }

    private class MemoryStore(var text: String? = null) : AppearanceStore {
        override fun load() = text
        override fun save(text: String) {
            this.text = text
        }
    }

    @Test
    fun encodesAndDecodesEveryChoice() {
        for (mode in ThemeMode.entries) for (style in HomeStyle.entries) for (palette in AccentPalette.entries) {
            val a = Appearance(mode, style, palette)
            assertEquals(a, Appearance.decode(a.encode()))
        }
    }

    @Test
    fun missingOrUnknownPartsKeepTheirDefaults() {
        assertEquals(Appearance(), Appearance.decode(null))
        assertEquals(Appearance(), Appearance.decode("garbage"))
        assertEquals(Appearance(mode = ThemeMode.Dark), Appearance.decode("mode=dark;style=nope;palette="))
        assertEquals(Appearance(palette = AccentPalette.Rose), Appearance.decode(" palette = rose ;x=y"))
    }

    @Test
    fun changesApplyAndAreSaved() {
        val store = MemoryStore("mode=light;style=calm;palette=lime")
        AppAppearance.init(store)
        assertEquals(Appearance(ThemeMode.Light, HomeStyle.Calm, AccentPalette.Lime), AppAppearance.current.value)
        AppAppearance.setMode(ThemeMode.Dark)
        AppAppearance.setStyle(HomeStyle.Orbit)
        AppAppearance.setPalette(AccentPalette.Violet)
        assertEquals(Appearance(ThemeMode.Dark, HomeStyle.Orbit, AccentPalette.Violet), AppAppearance.current.value)
        assertEquals("mode=dark;style=orbit;palette=violet", store.text)
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return max(la, lb) / min(la, lb)
    }

    private fun assertReadable(fg: Color, bg: Color, what: String) =
        assertTrue(contrast(fg, bg) >= 4.5f, "$what: contrast ${contrast(fg, bg)} < 4.5")

    @Test
    fun everyPaletteKeepsTextReadableOnBothThemes() {
        for (palette in AccentPalette.entries) {
            for (dark in listOf(false, true)) {
                val c = mersalColors(dark, palette)
                val tag = "$palette ${if (dark) "dark" else "light"}"
                assertReadable(c.primary, c.surface, "$tag primary on surface")
                assertReadable(c.primary, c.background, "$tag primary on background")
                assertReadable(c.onAction, c.action, "$tag onAction on action")
                assertReadable(c.onBubbleOut, c.bubbleOut, "$tag text on own bubble")
                assertReadable(c.mutedOnBubbleOut, c.bubbleOut, "$tag muted on own bubble")
                assertReadable(c.linkOnBubbleOut, c.bubbleOut, "$tag link on own bubble")
                assertReadable(Color(0xFFFCA5A5), c.bubbleOut, "$tag 'Not delivered' on own bubble")
            }
        }
    }
}
