package com.aslan.mersal.node

import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith

class JvmNodePlatformTest {
    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

    @Test
    fun listenHostReachesTheTransport(): Unit = runBlocking {
        val dir = Files.createTempDirectory("jvm-node-platform").toFile()
        try {
            val transport = JvmNodePlatform(File(dir, "data"), File(dir, "save"), listenHost = loopback)
                .loadIdentity().transport
            // Bound to 127.0.0.1, the node's listener must refuse a port another socket holds there
            // instead of sharing it (a wildcard listener would accept, and lose loopback connections).
            ServerSocket(0, 0, loopback).use { foreign ->
                assertFailsWith<IOException> { transport.listen(foreign.localPort) { }.close() }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
