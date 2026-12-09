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
        assertEquals("abc\u2026", displaySafe("abcdefgh", 4))
        assertEquals("abc", displaySafe("abc", 3))
    }

    @Test
    fun neverSplitsSurrogatePairs() {
        val r = displaySafe("ab\uD83D\uDE00cd", 4)
        assertEquals("ab\u2026", r)
    }
}
