package com.aslan.mersal.protocol

import kotlinx.coroutines.channels.Channel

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
