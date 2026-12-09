package com.aslan.mersal.discovery

import kotlinx.coroutines.flow.StateFlow

const val SERVICE_TYPE = "_mersal._tcp.local."

private const val TXT_VERSION = "1"
private const val MAX_NAME = 64
private const val MAX_TXT_VALUE_BYTES = 200
private const val MAX_LABEL_BYTES = 63

/** Truncates [s] to at most [maxBytes] UTF-8 bytes without splitting a character. */
internal fun truncateUtf8(s: String, maxBytes: Int): String {
    if (s.encodeToByteArray().size <= maxBytes) return s
    val sb = StringBuilder()
    var used = 0
    var i = 0
    while (i < s.length) {
        val cp = if (s[i].isHighSurrogate() && i + 1 < s.length) s.substring(i, i + 2) else s.substring(i, i + 1)
        val n = cp.encodeToByteArray().size
        if (used + n > maxBytes) break
        sb.append(cp)
        used += n
        i += cp.length
    }
    return sb.toString()
}

/** DNS-SD instance name `"name (id8)"`, at most 63 UTF-8 bytes (one DNS label). */
fun serviceInstanceName(name: String, deviceId: String): String {
    val suffix = " (${truncateUtf8(deviceId, 8)})"
    val room = MAX_LABEL_BYTES - suffix.encodeToByteArray().size
    return truncateUtf8(name, room) + suffix
}

/** Replaces any entry with the same deviceId in place (keeps order), else appends. */
internal fun List<PeerEndpoint>.upsert(peer: PeerEndpoint): List<PeerEndpoint> {
    val idx = indexOfFirst { it.advert.deviceId == peer.advert.deviceId }
    return if (idx < 0) this + peer else toMutableList().also { it[idx] = peer }
}

data class Advert(
    val deviceId: String,
    val name: String,
    val platform: String,
    val port: Int,
) {
    fun toTxt(): Map<String, String> = mapOf(
        "id" to truncateUtf8(deviceId, MAX_TXT_VALUE_BYTES),
        "name" to truncateUtf8(name, MAX_TXT_VALUE_BYTES),
        "platform" to truncateUtf8(platform, MAX_TXT_VALUE_BYTES),
        "v" to TXT_VERSION,
    )

    companion object {
        fun fromTxt(txt: Map<String, String>, port: Int): Advert? {
            if (txt["v"] != TXT_VERSION) return null
            val id = txt["id"]?.takeIf { it.isNotBlank() } ?: return null
            val name = (txt["name"] ?: id.take(8)).take(MAX_NAME)
            return Advert(id, name, txt["platform"] ?: "unknown", port)
        }
    }
}

data class PeerEndpoint(val advert: Advert, val host: String)

interface Discovery {
    val peers: StateFlow<List<PeerEndpoint>>

    /** Advertises [self] and starts browsing. Throws [IllegalStateException] if already started. */
    suspend fun start(self: Advert)

    /**
     * Starts browsing without advertising (send-only nodes), ignoring adverts for [selfId]. [stop]
     * ends it as it ends [start]. Throws [IllegalStateException] if already started; the default
     * throws [UnsupportedOperationException] (only NwDiscovery supports it).
     */
    suspend fun startBrowsingOnly(selfId: String): Unit =
        throw UnsupportedOperationException("Browse-only discovery is not supported on this platform")

    suspend fun stop()
}
