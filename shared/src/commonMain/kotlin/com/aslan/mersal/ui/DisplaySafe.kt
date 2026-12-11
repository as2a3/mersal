package com.aslan.mersal.ui

/**
 * Makes a peer-provided string safe to show: drops control characters, LRM/RLM (U+200E/F) and bidi
 * overrides/isolates (U+202A-U+202E, U+2066-U+2069), then truncates so the result is at most [max] chars including a
 * trailing ellipsis, never splitting a surrogate pair.
 */
fun displaySafe(s: String, max: Int): String {
    val clean = clean(s)
    if (clean.length <= max) return clean
    if (max <= 0) return ""
    var end = max - 1
    if (end > 0 && clean[end - 1].isHighSurrogate()) end--
    return clean.substring(0, end) + "\u2026"
}

/**
 * A peer-provided file name made safe to show (as [displaySafe]) and shortened to at most [max]
 * chars by cutting the middle, so the end, and with it the real extension, is always visible:
 * "very-long-name….exe". Never splits a surrogate pair.
 */
fun displayFileName(name: String, max: Int): String {
    val clean = clean(name)
    if (clean.length <= max) return clean
    if (max <= 1) return "\u2026".take(max)
    val dot = clean.lastIndexOf('.')
    val extension = if (dot > 0) clean.length - dot else 0
    // Keep the whole extension (or as much of the end as fits), and at least half of the room.
    var tail = maxOf(extension, (max - 1) / 2).coerceAtMost(max - 1)
    var head = max - 1 - tail
    var tailStart = clean.length - tail
    if (clean[tailStart].isLowSurrogate()) tailStart++ // Don't start inside a pair.
    if (head > 0 && clean[head - 1].isHighSurrogate()) head--
    return clean.substring(0, head) + "\u2026" + clean.substring(tailStart)
}

private fun clean(s: String): String = buildString(s.length) {
    for (c in s) {
        val bidi = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\u200E' || c == '\u200F'
        if (!bidi && !c.isISOControl()) append(c)
    }
}

/**
 * An app-built message (from [com.aslan.mersal.i18n.Strings], whose arguments are already
 * display-safe) made safe to show at most [max] chars long: like [displaySafe], but it keeps the
 * directional isolates (U+2066–U+2069) the strings put around names, dropping any unmatched
 * closing one and closing any left open (also when the cut falls inside one).
 */
fun displayMessage(s: String, max: Int): String {
    val kept = buildString(s.length) {
        for (c in s) {
            val isolate = c in '⁦'..'⁩'
            val bidi = c in '‪'..'‮' || c == '‎' || c == '‏'
            if (isolate || (!bidi && !c.isISOControl())) append(c)
        }
    }
    val cut = if (kept.length <= max || max <= 0) {
        if (max <= 0) "" else kept
    } else {
        var end = max - 1
        if (end > 0 && kept[end - 1].isHighSurrogate()) end--
        kept.substring(0, end) + "…"
    }
    return buildString(cut.length + 4) {
        var open = 0
        for (c in cut) {
            when (c) {
                '⁦', '⁧', '⁨' -> { open++; append(c) }
                '⁩' -> if (open > 0) { open--; append(c) }
                else -> append(c)
            }
        }
        repeat(open) { append('⁩') }
    }
}
