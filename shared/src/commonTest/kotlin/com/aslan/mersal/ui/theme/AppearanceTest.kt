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

    private class MemoryStore(var text: String? = null) : TextStore {
        override fun load() = text
        override fun save(text: String) {
            this.text = text
        }
    }

    @Test
    fun encodesAndDecodesEveryChoice() {
        for (mode in ThemeMode.entries) for (style in HomeStyle.entries) {
            val a = Appearance(mode, style)
            assertEquals(a, Appearance.decode(a.encode()))
        }
    }

    @Test
    fun missingOrUnknownPartsKeepTheirDefaults() {
        assertEquals(Appearance(), Appearance.decode(null))
        assertEquals(Appearance(), Appearance.decode("garbage"))
        assertEquals(Appearance(mode = ThemeMode.Dark), Appearance.decode("mode=dark;style=nope;palette="))
        assertEquals(Appearance(style = HomeStyle.Calm), Appearance.decode(" style = calm ;palette=rose;x=y"))
    }

    @Test
    fun changesApplyAndAreSaved() {
        // An older save may still carry a palette; it is ignored, and dropped on the next save.
        val store = MemoryStore("mode=light;style=calm;palette=lime")
        AppAppearance.init(store)
        assertEquals(Appearance(ThemeMode.Light, HomeStyle.Calm), AppAppearance.current.value)
        AppAppearance.setMode(ThemeMode.Dark)
        AppAppearance.setStyle(HomeStyle.Orbit)
        assertEquals(Appearance(ThemeMode.Dark, HomeStyle.Orbit), AppAppearance.current.value)
        assertEquals("mode=dark;style=orbit", store.text)
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return max(la, lb) / min(la, lb)
    }

    private fun assertReadable(fg: Color, bg: Color, what: String) =
        assertTrue(contrast(fg, bg) >= 4.5f, "$what: contrast ${contrast(fg, bg)} < 4.5")

    @Test
    fun textIsReadableOnBothThemes() {
        for (dark in listOf(false, true)) {
            val c = mersalColors(dark)
            val tag = if (dark) "dark" else "light"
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
