package com.aslan.mersal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class AppIconTest {
    @Test
    fun theAppIconIsBundled() {
        val image = assertNotNull(appIconImage(), "mersal-icon.png missing from the desktop resources")
        assertEquals(256, image.width)
        assertEquals(256, image.height)
    }
}
