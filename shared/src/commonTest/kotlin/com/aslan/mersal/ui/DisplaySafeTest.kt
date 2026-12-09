package com.aslan.mersal.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class DisplaySafeTest {
    @Test
    fun stripsControlAndBidiChars() {
        assertEquals("abcdef", displaySafe("a‮b\u0000c\n⁦d⁩e‪f", 50))
    }

    @Test
    fun truncatesWithEllipsis() {
        assertEquals("abc…", displaySafe("abcdefgh", 3))
        assertEquals("abc", displaySafe("abc", 3))
    }
}
