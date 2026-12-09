package com.aslan.mersal.node

import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.trust.TextStorage

/** This device's persistent identity: its id (the certificate's CN) and a transport presenting that certificate. */
class NodeIdentity(val deviceId: String, val transport: SecureTransport)

/** What [MersalNode] needs from the platform: identity, persistent storage and where received files go. */
interface NodePlatform {
    /** Loads the identity, creating and persisting one on first use. May block; called once, off the main thread. */
    suspend fun loadIdentity(): NodeIdentity

    /** Storage for the trusted peers (`trust.json` equivalent). */
    fun trustStorage(): TextStorage

    /** Storage for the user's settings (`settings.json` equivalent). */
    fun settingsStorage(): TextStorage

    /** Where received files are saved. */
    fun fileSink(): FileSink
}
