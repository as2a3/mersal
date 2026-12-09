package com.aslan.mersal.ui

/**
 * Makes a peer-provided string safe to show: drops control characters and bidi overrides/isolates
 * (U+202A-U+202E, U+2066-U+2069), then truncates so the result is at most [max] chars including a
 * trailing ellipsis, never splitting a surrogate pair.
 */
fun displaySafe(s: String, max: Int): String {
    val clean = buildString(s.length) {
        for (c in s) {
            val bidi = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'
            if (!bidi && !c.isISOControl()) append(c)
        }
    }
    if (clean.length <= max) return clean
    if (max <= 0) return ""
    var end = max - 1
    if (end > 0 && clean[end - 1].isHighSurrogate()) end--
    return clean.substring(0, end) + "\u2026"
}
