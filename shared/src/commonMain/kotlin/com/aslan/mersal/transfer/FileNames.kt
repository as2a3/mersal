package com.aslan.mersal.transfer

/** Turns sender-supplied names into safe file names for the save folder. */
object FileNames {
    private const val MAX_LENGTH = 200
    private const val MAX_EXTENSION = 20
    private const val FALLBACK = "file"
    private const val FORBIDDEN = ":*?\"<>|"

    fun sanitize(raw: String): String {
        val last = raw.substring(raw.lastIndexOfAny(charArrayOf('/', '\\')) + 1)
        val cleaned = last
            .filter { !isHidden(it) && it !in FORBIDDEN }
            .trim { it == ' ' || it == '.' }
        if (cleaned.isEmpty()) return FALLBACK
        return truncate(cleaned)
    }

    /**
     * Characters that are invisible or reorder text, which could disguise the real extension:
     * C0/C1 controls and DEL, LRM/RLM (U+200E/F), bidi embeddings and overrides (U+202A-U+202E)
     * and isolates (U+2066-U+2069).
     */
    private fun isHidden(c: Char): Boolean =
        c.code < 0x20 || c.code in 0x7F..0x9F || c == '\u200E' || c == '\u200F' ||
            c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    /**
     * [name] if it is free, else "[name] [stamp]" (the time it arrived, before the extension), and
     * "[name] [stamp] (n)" if even that is taken.
     */
    fun unique(name: String, stamp: String = fileTimestamp(), exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val (base, ext) = split(name)
        var i = 0
        while (true) {
            val suffix = " $stamp" + if (i == 0) "" else " ($i)"
            val keep = (MAX_LENGTH - ext.length - suffix.length).coerceAtLeast(0)
            val candidate = safePrefix(base, keep) + suffix + ext
            if (!exists(candidate)) return candidate
            i++
        }
    }

    /** Splits into base and extension (with leading dot); extension is empty when absent or absurdly long. */
    private fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || name.length - dot - 1 > MAX_EXTENSION) return name to ""
        return name.substring(0, dot) to name.substring(dot)
    }

    private fun truncate(name: String): String {
        if (name.length <= MAX_LENGTH) return name
        val (base, ext) = split(name)
        return safePrefix(base, MAX_LENGTH - ext.length) + ext
    }

    private fun safePrefix(s: String, n: Int): String {
        if (n >= s.length) return s
        val end = if (n > 0 && s[n - 1].isHighSurrogate()) n - 1 else n
        return s.substring(0, end)
    }
}
