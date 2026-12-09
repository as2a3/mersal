package com.aslan.mersal.trust

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.ProtocolJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable

/** A single persisted text blob (e.g. a file or a preferences key). */
interface TextStorage {
    fun read(): String?

    fun write(text: String)
}

class MemoryTextStorage : TextStorage {
    private var text: String? = null

    override fun read(): String? = text

    override fun write(text: String) {
        this.text = text
    }
}

/** fingerprintHex is the lowercase hex SHA-256 of the peer's certificate DER. */
@Serializable
data class TrustedPeer(val deviceId: String, val name: String, val fingerprintHex: String)

class TrustStore(private val storage: TextStorage) {
    private val state = MutableStateFlow(load())

    val peers: StateFlow<List<TrustedPeer>> = state.asStateFlow()

    fun isTrusted(deviceId: String, fp: Fingerprint): Boolean =
        state.value.any { it.deviceId == deviceId && it.fingerprintHex.equals(fp.hex, ignoreCase = true) }

    /** Adds [peer], replacing any entry with the same deviceId, and persists. */
    fun add(peer: TrustedPeer) {
        persist(state.updateAndGet { list -> list.filterNot { it.deviceId == peer.deviceId } + peer })
    }

    fun remove(deviceId: String) {
        persist(state.updateAndGet { list -> list.filterNot { it.deviceId == deviceId } })
    }

    private fun persist(list: List<TrustedPeer>) {
        storage.write(ProtocolJson.encodeToString(list))
    }

    private fun load(): List<TrustedPeer> {
        val text = storage.read() ?: return emptyList()
        return try {
            ProtocolJson.decodeFromString<List<TrustedPeer>>(text)
        } catch (e: SerializationException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
    }
}
