package com.aslan.mersal.protocol

import kotlinx.coroutines.channels.Channel
import kotlin.coroutines.CoroutineContext

interface FrameChannel : AutoCloseable {
    suspend fun send(frame: Frame)

    /** Returns null once the peer has closed. */
    suspend fun receive(): Frame?
}

private class InMemoryFrameChannel(
    private val outgoing: Channel<Frame>,
    private val incoming: Channel<Frame>,
) : FrameChannel {
    override suspend fun send(frame: Frame) {
        outgoing.send(frame)
    }

    override suspend fun receive(): Frame? = incoming.receiveCatching().getOrNull()

    override fun close() {
        outgoing.close()
        incoming.cancel()
    }
}

fun inMemoryChannelPair(): Pair<FrameChannel, FrameChannel> {
    val aToB = Channel<Frame>(Channel.UNLIMITED)
    val bToA = Channel<Frame>(Channel.UNLIMITED)
    return InMemoryFrameChannel(aToB, bToA) to InMemoryFrameChannel(bToA, aToB)
}

/**
 * Coroutine context marker for channel I/O that waits on a user's decision (the pairing
 * confirmation, an incoming offer, or the receiver deciding on our offer). Transports with an
 * idle timeout allow such reads a much longer limit. Use as `async(AwaitingUserDecision) { ... }`.
 */
object AwaitingUserDecision : CoroutineContext.Element, CoroutineContext.Key<AwaitingUserDecision> {
    override val key: CoroutineContext.Key<*> get() = this
}
