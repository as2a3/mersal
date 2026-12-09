package com.aslan.mersal.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val ProtocolJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Suppress("EnumEntryName")
enum class Intent { pair, transfer }

@Suppress("EnumEntryName")
enum class ItemKind { file, text, link }

@Serializable
data class Hello(
    val protocolVersion: Int = 1,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val intent: Intent,
    val nonce: String? = null,
)

@Serializable
data class PairConfirm(val accepted: Boolean)

@Serializable
data class OfferItem(
    val name: String,
    val size: Long,
    val mime: String,
    val kind: ItemKind,
    val text: String? = null,
)

@Serializable
data class Offer(val transferId: String, val items: List<OfferItem>)

/** reason is one of "declined", "untrusted", "busy". */
@Serializable
data class Reject(val reason: String)

/** sha256 is lowercase hex. */
@Serializable
data class ItemEnd(val index: Int, val sha256: String)

@Serializable
data class ErrorMsg(val code: String, val message: String)

inline fun <reified T> Frame.decode(): T =
    try {
        ProtocolJson.decodeFromString<T>(payload.decodeToString())
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProtocolException("Malformed $type payload: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw ProtocolException("Malformed $type payload: ${e.message}")
    }

inline fun <reified T> jsonFrame(type: FrameType, msg: T): Frame =
    Frame(type, ProtocolJson.encodeToString(msg).encodeToByteArray())
