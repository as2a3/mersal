package com.aslan.mersal.discovery

import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Run in a child JVM by [DnsSdOrphanTest]: starts discovery for deviceId args[0] and waits to be killed. */
object DnsSdOrphanChild {
    @JvmStatic
    fun main(args: Array<String>) {
        runBlocking { DnsSdDiscovery().start(Advert(args[0], "Orphan Test", "desktop", 40013)) }
        Thread.sleep(120_000)
    }
}

/**
 * A SIGKILLed app runs no shutdown hook, so nothing kills its dns-sd children from the app side. A
 * dns-sd only notices its parent is gone when it next writes (SIGPIPE), and a registered `dns-sd -R`
 * never writes again: left running, it keeps advertising a device that is gone.
 */
class DnsSdOrphanTest {
    /** PIDs of dns-sd processes whose command line mentions [token] (any parent). */
    private fun dnsSdWith(token: String): List<String> {
        val p = ProcessBuilder("/usr/bin/pgrep", "-f", "dns-sd .*$token").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(5, TimeUnit.SECONDS)
        return out.lines().filter { it.isNotBlank() }
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    @Test
    fun sigkilledAppLeavesNoDnsSdAdvertRunning() {
        assumeTrue("dns-sd not available", DnsSdDiscovery.isAvailable())
        val id = UUID.randomUUID().toString()
        val java = ProcessHandle.current().info().command().orElse(File(System.getProperty("java.home"), "bin/java").path)
        val child = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), DnsSdOrphanChild::class.java.name, id)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        try {
            assertTrue(waitFor(20_000) { dnsSdWith(id).isNotEmpty() }, "the child never started dns-sd -R")
            // Let dns-sd finish registering: killed while it still has output to write, it dies of
            // SIGPIPE anyway. The orphan case is a registered dns-sd -R, which never writes again.
            Thread.sleep(3_000)
            child.destroyForcibly() // SIGKILL: no shutdown hook runs.
            child.waitFor(5, TimeUnit.SECONDS)
            waitFor(5_000) { dnsSdWith(id).isEmpty() }
            assertEquals(emptyList(), dnsSdWith(id), "dns-sd still running after its app was SIGKILLed")
        } finally {
            child.destroyForcibly()
            ProcessBuilder("/usr/bin/pkill", "-f", "dns-sd .*$id").start().waitFor(5, TimeUnit.SECONDS)
        }
    }
}
