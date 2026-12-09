package com.aslan.mersal.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Shared control flow for the pairing and transfer sessions.
 * A [SessionAbort] ends the session with [reason], and [guarded] sends ERROR{reason} first if
 * [notifyPeer] is set.
 */
internal class SessionAbort(val reason: String, val notifyPeer: Boolean = false) : Exception(reason)

/**
 * Runs [block] and turns a [SessionAbort] into `failed(reason)`. If the abort asks for it, it
 * first sends a best-effort ERROR{reason, message(reason)}.
 */
internal suspend fun <R> FrameChannel.guarded(
    failed: (reason: String) -> R,
    message: (reason: String) -> String,
    block: suspend () -> R,
): R =
    try {
        block()
    } catch (e: SessionAbort) {
        if (e.notifyPeer) trySend(jsonFrame(FrameType.ERROR, ErrorMsg(e.reason, message(e.reason))))
        failed(e.reason)
    }

internal inline fun <reified T> Frame.decodeOrAbort(): T =
    try {
        decode<T>()
    } catch (e: ProtocolException) {
        throw SessionAbort("protocol", notifyPeer = true)
    }

/**
 * Runs channel I/O, mapping a malformed frame (ProtocolException) to "protocol" and other
 * transport failures to "disconnected". A CancellationException is
 * only treated as a transport failure while this coroutine is still active (an in-memory
 * channel cancelled by the peer's close() throws one); real cancellation is rethrown.
 */
internal suspend inline fun <T> io(block: () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        throw SessionAbort("disconnected")
    } catch (e: SessionAbort) {
        throw e
    } catch (e: ProtocolException) {
        throw SessionAbort("protocol", notifyPeer = true)
    } catch (e: Exception) {
        throw SessionAbort("disconnected")
    }

internal suspend fun FrameChannel.sendOrAbort(frame: Frame) = io { send(frame) }

/**
 * Next frame; aborts with "disconnected" on EOF/I-O failure. A peer ERROR aborts with its code
 * if that code is in [peerCodes], else with "protocol".
 */
internal suspend fun FrameChannel.receiveOrAbort(peerCodes: Set<String> = setOf("version")): Frame {
    val frame = io { receive() } ?: throw SessionAbort("disconnected")
    if (frame.type == FrameType.ERROR) {
        val code = try {
            frame.decode<ErrorMsg>().code
        } catch (e: ProtocolException) {
            null
        }
        throw SessionAbort(if (code in peerCodes) code!! else "protocol")
    }
    return frame
}

/** Best-effort send; swallows transport failures but not cancellation of this coroutine. */
internal suspend fun FrameChannel.trySend(frame: Frame) {
    try {
        sendOrAbort(frame)
    } catch (e: SessionAbort) {
        // Peer already gone; nothing more to tell it.
    }
}
