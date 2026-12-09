package com.aslan.mersal.trust

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.ProtocolJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerializationException
import kotlin.concurrent.Volatile
import kotlinx.serialization.Serializable

/** A single persisted text blob (e.g. a file or a preferences key). */
interface TextStorage {
    fun read(): String?

    fun write(text: String)
}

/** In-memory storage for tests. Reads and writes are visible across threads (@Volatile). */
class MemoryTextStorage : TextStorage {
    @Volatile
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
        state.update { list -> list.filterNot { it.deviceId == peer.deviceId } + peer }
        persistLatest()
    }

    fun remove(deviceId: String) {
        state.update { list -> list.filterNot { it.deviceId == deviceId } }
        persistLatest()
    }

    /**
     * Writes the current list, repeating until no concurrent update happened in between. Each
     * caller's last write is of a snapshot that was still current after the write, so the final
     * write to storage is always the final in-memory state, even under concurrent add/remove.
     * (Common code has no plain lock without atomicfu.) Every update yields a new list instance,
     * so an identity check detects any intervening update.
     */
    private fun persistLatest() {
        do {
            val snapshot = state.value
            storage.write(ProtocolJson.encodeToString(snapshot))
        } while (state.value !== snapshot)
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
