package com.aslan.mersal.node

import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.DeviceIdentity
import com.aslan.mersal.platform.DirectoryFileSink
import com.aslan.mersal.platform.FileTextStorage
import com.aslan.mersal.platform.TlsTransport
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.trust.TextStorage
import java.io.File
import java.net.InetAddress

/** Fixed PKCS12 password (ruling R3). Keychain/Keystore-backed protection comes in a later phase. */
private val IDENTITY_PASSWORD = "mersal-identity-v1".toCharArray()

/**
 * Files under [dataDir] (`identity.p12`, `trust.json`, `settings.json`), received files in
 * [saveDir], and a [TlsTransport] that obeys [limits].
 */
class JvmNodePlatform(
    private val dataDir: File,
    private val saveDir: File,
    private val limits: ConnectionLimits = ConnectionLimits(),
    /** Address the node listens on; null (production) means all interfaces. See [TlsTransport]. */
    private val listenHost: InetAddress? = null,
    /** Builds the sink for each receive session; null means [saveDir]. */
    private val fileSinkFactory: (() -> FileSink)? = null,
) : NodePlatform {
    override suspend fun loadIdentity(): NodeIdentity {
        val identity = DeviceIdentity.loadOrCreate(File(dataDir, "identity.p12"), IDENTITY_PASSWORD)
        return NodeIdentity(identity.deviceId, TlsTransport(identity, limits = limits, listenHost = listenHost))
    }

    override fun trustStorage(): TextStorage = FileTextStorage(File(dataDir, "trust.json"))

    override fun settingsStorage(): TextStorage = FileTextStorage(File(dataDir, "settings.json"))

    override fun fileSink(): FileSink = fileSinkFactory?.invoke() ?: DirectoryFileSink(saveDir)
}
