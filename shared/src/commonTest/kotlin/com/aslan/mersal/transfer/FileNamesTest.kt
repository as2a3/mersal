package com.aslan.mersal.transfer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileNamesTest {
    @Test fun stripsPathAndLeadingDots() = assertEquals("bashrc", FileNames.sanitize("../../.bashrc"))
    @Test fun stripsWindowsPath() = assertEquals("a.txt", FileNames.sanitize("C:\\Users\\x\\a.txt"))
    @Test fun removesColon() = assertEquals("con", FileNames.sanitize("con:"))
    @Test fun removesControlChars() = assertEquals("ab.txt", FileNames.sanitize("a\u0000b\u007f.txt"))
    @Test fun removesBidiAndInvisibleChars() {
        // "invoice<RLO>fdp.exe" would render as "invoiceexe.pdf".
        assertEquals("invoicefdp.exe", FileNames.sanitize("invoice\u202Efdp.exe"))
        assertEquals("abcdefgh.txt", FileNames.sanitize("a\u202Ab\u202Bc\u202Cd\u202De\u2066f\u2067g\u2068h\u2069.txt"))
        assertEquals("ab.txt", FileNames.sanitize("a\u200E\u200Fb.txt"))
        assertEquals("ab.txt", FileNames.sanitize("a\u0080\u0085\u009Fb.txt"))
        assertEquals("file", FileNames.sanitize("\u202E\u2066"))
        assertEquals("caf\u00E9.txt", FileNames.sanitize("caf\u00E9.txt"), "printable non-ASCII is kept")
    }
    @Test fun emptyBecomesFile() {
        assertEquals("file", FileNames.sanitize(""))
        assertEquals("file", FileNames.sanitize(" .. "))
        assertEquals("file", FileNames.sanitize("dir/"))
    }
    @Test fun removesReservedChars() = assertEquals("report.pdf", FileNames.sanitize("re:port?.pdf"))

    @Test fun truncatesKeepingExtension() {
        val r = FileNames.sanitize("x".repeat(300) + ".pdf")
        assertEquals(200, r.length)
        assertTrue(r.endsWith(".pdf"))
    }

    @Test fun absurdExtensionHardTruncates() {
        val r = FileNames.sanitize("a." + "e".repeat(300))
        assertEquals(200, r.length)
    }

    @Test fun truncationDoesNotSplitSurrogatePair() {
        // "x"*199 + emoji (2 UTF-16 units) + ".pdf": base cut at 196 would be fine; force boundary.
        val name = "x".repeat(195) + "\uD83D\uDE00" + "y".repeat(10) + ".pdf"
        val r = FileNames.sanitize(name)
        assertTrue(r.length <= 200)
        assertTrue(r.endsWith(".pdf"))
        // base keep = 196: emoji occupies 195..196, so cut at 196 would split it.
        assertEquals("x".repeat(195) + ".pdf", r)
        val noExt = FileNames.sanitize("x".repeat(199) + "\uD83D\uDE00" + "tail")
        assertEquals("x".repeat(199), noExt)
    }

    private val t = "2026-12-11 16-48-22"

    @Test fun uniqueAddsTimestamp() =
        assertEquals("a 2026-12-11 16-48-22.txt", FileNames.unique("a.txt", t) { it == "a.txt" })
    @Test fun uniqueAddsCounterAfterTimestamp() =
        assertEquals(
            "a 2026-12-11 16-48-22 (2).txt",
            FileNames.unique("a.txt", t) { it in setOf("a.txt", "a $t.txt", "a $t (1).txt") },
        )
    @Test fun uniqueNoExtension() = assertEquals("README $t", FileNames.unique("README", t) { it == "README" })
    @Test fun uniqueReturnsNameWhenFree() = assertEquals("a.txt", FileNames.unique("a.txt", t) { false })

    @Test fun uniqueRespectsLengthCap() {
        val name = "x".repeat(196) + ".txt"
        val r = FileNames.unique(name, t) { it == name }
        assertEquals(200, r.length)
        assertTrue(r.endsWith(" $t.txt"))
    }

    @Test fun timestampIsFileSafe() =
        assertTrue(Regex("""\d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}""").matches(fileTimestamp()))
}
