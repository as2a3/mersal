package com.aslan.mersal.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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

    @Test
    fun stripsDirectionMarks() {
        assertEquals("ab", displaySafe("a\u200E\u200Fb", 50))
    }

    @Test
    fun fileNameShortNamesAreUnchanged() {
        assertEquals("photo.jpg", displayFileName("photo.jpg", 20))
    }

    @Test
    fun fileNameKeepsExtensionWhenTruncated() {
        val r = displayFileName("invoice-" + "x".repeat(100) + ".pdf.exe", 20)
        assertEquals(20, r.length)
        assertTrue(r.endsWith(".exe"), r)
        assertTrue(r.startsWith("invoice-"), r)
        assertTrue("\u2026" in r)
        // Padding meant to push the real extension out of view stays visible at the end.
        val padded = displayFileName("report.pdf" + " ".repeat(80) + ".exe", 30)
        assertTrue(padded.endsWith(".exe"), padded)
    }

    @Test
    fun fileNameWithHugeExtensionShowsTheEnd() {
        val r = displayFileName("a." + "e".repeat(50) + "Z", 10)
        assertEquals("\u2026" + "e".repeat(8) + "Z", r)
    }

    @Test
    fun fileNameStripsBidiBeforeTruncating() {
        assertEquals("invoicefdp.exe", displayFileName("invoice\u202Efdp.exe", 60))
    }

    @Test
    fun fileNameNeverSplitsSurrogatePairs() {
        val emoji = "\uD83D\uDE00"
        val r = displayFileName("ab$emoji" + "c".repeat(20) + "$emoji.txt", 9)
        assertTrue(r.length <= 9, r)
        assertTrue(r.endsWith(".txt"))
        for (i in r.indices) {
            if (r[i].isHighSurrogate()) assertTrue(i + 1 < r.length && r[i + 1].isLowSurrogate(), r)
            if (r[i].isLowSurrogate()) assertTrue(i > 0 && r[i - 1].isHighSurrogate(), r)
        }
    }
}
