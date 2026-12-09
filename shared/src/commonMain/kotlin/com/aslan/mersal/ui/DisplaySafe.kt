package com.aslan.mersal.ui

/**
 * Makes a peer-provided string safe to show: drops control characters and bidi overrides/isolates
 * (U+202A-U+202E, U+2066-U+2069), then truncates to [max] chars (with an ellipsis).
 */
fun displaySafe(s: String, max: Int): String {
    val clean = buildString(s.length) {
        for (c in s) {
            val bidi = c in '‪'..'‮' || c in '⁦'..'⁩'
            if (!bidi && !c.isISOControl()) append(c)
        }
    }
    return if (clean.length <= max) clean else clean.take(max).trimEnd() + "…"
}
