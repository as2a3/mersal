package com.aslan.mersal.node

/** What a [MersalNode] does on the network and on disk. */
enum class NodeMode {
    /** Listens, advertises, browses, pairs, receives, sends, and persists trust and settings. */
    Full,

    /**
     * Only sends to already-paired devices (the iOS share extension): never listens, never
     * advertises (browses only), never pairs, and never writes trust or settings; it reads them.
     */
    SendOnly,
}
