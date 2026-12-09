package com.aslan.mersal.discovery

/** Parsers for the text output of macOS `/usr/bin/dns-sd` (see [DnsSdDiscovery]). */
internal object DnsSdOutput {
    /** kDNSServiceFlagsMoreComing: more results are already queued. */
    private const val FLAG_MORE_COMING = 0x1

    data class BrowseEvent(val added: Boolean, val ifIndex: Int, val instance: String)

    data class Reachable(val host: String, val port: Int, val ifIndex: Int?)

    data class Address(val address: String, val ifIndex: Int, val moreComing: Boolean)

    // Timestamps are right-aligned ("  0:01:02.427"), so lines may start with spaces.
    private val browseLine = Regex("""^\s*\S+\s+(Add|Rmv)\s+[0-9A-Fa-f]+\s+(-?\d+)\s+(\S+)\s+(\S+)\s+(.+)$""")
    private val reachLine = Regex("""can be reached at (\S+):(\d+)(?: \(interface (-?\d+)\))?""")
    private val addrLine = Regex("""^\s*\S+\s+Add\s+([0-9A-Fa-f]+)\s+(-?\d+)\s+(\S+)\s+(\d{1,3}(?:\.\d{1,3}){3})(?:\s|$)""")

    /** One `dns-sd -B` result line, or null for headers and anything else. */
    fun parseBrowse(line: String): BrowseEvent? {
        val m = browseLine.matchEntire(line.trimEnd()) ?: return null
        val (op, ifIndex, _, _, instance) = m.destructured
        return BrowseEvent(op == "Add", ifIndex.toInt(), instance)
    }

    /** The `can be reached at HOST:PORT (interface N)` line of `dns-sd -L`; HOST loses its trailing dot. */
    fun parseReachable(line: String): Reachable? {
        val m = reachLine.find(line) ?: return null
        val port = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = m.groupValues[1].removeSuffix(".").takeIf { it.isNotEmpty() } ?: return null
        return Reachable(host, port, m.groupValues[3].toIntOrNull())
    }

    /** An IPv4 `Add` line of `dns-sd -G v4`, or null. */
    fun parseAddress(line: String): Address? {
        val m = addrLine.find(line) ?: return null
        val (flags, ifIndex, _, address) = m.destructured
        val f = flags.toLongOrNull(16) ?: return null
        return Address(address, ifIndex.toInt(), f and FLAG_MORE_COMING.toLong() != 0L)
    }

    /**
     * The TXT line `dns-sd -L` prints after the reachable line: space-separated `key=value` items
     * where a literal space or shell metacharacter is written `\c`, a backslash `\\\\` and a control
     * character `\\xHH`. Items without `=` map to "".
     */
    fun parseTxt(line: String): Map<String, String> {
        val items = ArrayList<String>()
        val cur = StringBuilder()
        var inItem = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && line.startsWith("\\\\\\\\", i) -> { cur.append('\\'); i += 4; inItem = true }
                c == '\\' && i + 5 <= line.length && line.startsWith("\\\\x", i) &&
                    isHex(line[i + 3]) && isHex(line[i + 4]) -> {
                    cur.append(line.substring(i + 3, i + 5).toInt(16).toChar()); i += 5; inItem = true
                }
                c == '\\' && i + 1 < line.length -> { cur.append(line[i + 1]); i += 2; inItem = true }
                c == ' ' -> {
                    if (inItem) items += cur.toString()
                    cur.setLength(0); inItem = false; i++
                }
                else -> { cur.append(c); i++; inItem = true }
            }
        }
        if (inItem) items += cur.toString()
        return items.associate { item ->
            val eq = item.indexOf('=')
            if (eq < 0) item to "" else item.substring(0, eq) to item.substring(eq + 1)
        }
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** `dns-sd -R` drops a backslash and keeps the next character, so a literal backslash is doubled. */
    fun txtArg(key: String, value: String): String = "$key=${value.replace("\\", "\\\\")}"

    /** Picks the address on [preferredIf] if any, else the first non-loopback one, else the first. */
    fun pickAddress(addresses: List<Address>, preferredIf: Int?): String? =
        (addresses.firstOrNull { it.ifIndex == preferredIf && !it.address.startsWith("127.") }
            ?: addresses.firstOrNull { !it.address.startsWith("127.") }
            ?: addresses.firstOrNull())?.address
}
