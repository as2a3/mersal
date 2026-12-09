package com.aslan.mersal.discovery

import kotlinx.coroutines.flow.StateFlow

const val SERVICE_TYPE = "_mersal._tcp.local."

private const val TXT_VERSION = "1"
private const val MAX_NAME = 64

data class Advert(
    val deviceId: String,
    val name: String,
    val platform: String,
    val port: Int,
) {
    fun toTxt(): Map<String, String> = mapOf(
        "id" to deviceId,
        "name" to name,
        "platform" to platform,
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

    suspend fun stop()
}
