package com.aslan.mersal.discovery

import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Discovery through the macOS Bonjour daemon (mDNSResponder), driven by `/usr/bin/dns-sd`
 * subprocesses. Used on macOS where user-space multicast (JmDNS) can be blocked, e.g. by a
 * network-filter extension, while the system daemon still works.
 *
 * One `dns-sd -R` keeps the advert registered and one `dns-sd -B` browses; both are restarted
 * with backoff if they exit while started. Each newly seen instance is resolved with a short-lived
 * `dns-sd -L` and its host turned into an IPv4 address with `dns-sd -G v4`.
 */
class DnsSdDiscovery(private val dnsSd: String = DNS_SD) : Discovery {
    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    private val lock = Any()
    private var generation = 0
    private var job: Job? = null
    private val processes = HashSet<Process>()

    /** Browsed instance -> interfaces it is currently Added on. */
    private val instanceIfs = HashMap<String, MutableSet<Int>>()
    private val instanceToId = HashMap<String, String>()

    override suspend fun start(self: Advert) {
        val gen: Int
        val scope: CoroutineScope
        synchronized(lock) {
            check(job == null) { "Discovery already started" }
            gen = ++generation
            val j = SupervisorJob()
            job = j
            scope = CoroutineScope(
                j + Dispatchers.IO + CoroutineExceptionHandler { _, t -> log("unexpected error: $t") },
            )
        }
        val instance = serviceInstanceName(self.name, self.deviceId)
        val registerArgs = listOf("-R", instance, SERVICE, DOMAIN, self.port.toString()) +
            self.toTxt().map { (k, v) -> DnsSdOutput.txtArg(k, v) }
        scope.launch { supervise(gen, "register", registerArgs, onExit = {}, onLine = {}) }
        scope.launch {
            supervise(
                gen, "browse", listOf("-B", SERVICE, DOMAIN_DOT),
                onExit = { resetBrowse(gen) },
                onLine = { line -> onBrowseLine(gen, scope, self.deviceId, instance, line) },
            )
        }
    }

    override suspend fun stop() {
        val (j, procs) = synchronized(lock) {
            generation++
            val j = job
            job = null
            val ps = processes.toList()
            processes.clear()
            instanceIfs.clear()
            instanceToId.clear()
            _peers.value = emptyList()
            j to ps
        }
        if (j == null && procs.isEmpty()) return
        withContext(Dispatchers.IO + NonCancellable) {
            procs.forEach(::kill)
            procs.forEach { ignoring { it.waitFor(2, TimeUnit.SECONDS) } }
            procs.forEach(Orphans::untrack)
            j?.cancel()
            withTimeoutOrNull(3_000) { j?.join() }
        }
    }

    private fun isCurrent(gen: Int) = synchronized(lock) { generation == gen }

    /** Keeps `dns-sd [args]` running while [gen] is current, restarting it with backoff. */
    private suspend fun supervise(
        gen: Int,
        label: String,
        args: List<String>,
        onExit: () -> Unit,
        onLine: (String) -> Unit,
    ) {
        var backoff = MIN_BACKOFF_MS
        while (isCurrent(gen)) {
            val startedAt = System.nanoTime()
            val p = spawn(gen, args)
            if (p != null) {
                try {
                    p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        try {
                            onLine(line)
                        } catch (e: Exception) {
                            log("dns-sd $label: bad line '$line': $e")
                        }
                    }
                } catch (_: IOException) {
                } finally {
                    reap(p)
                }
            }
            if (!isCurrent(gen)) break
            onExit()
            if (System.nanoTime() - startedAt > TimeUnit.SECONDS.toNanos(30)) backoff = MIN_BACKOFF_MS
            log("dns-sd $label exited (${p?.let { runCatching { it.exitValue() }.getOrNull() }}); retrying in $backoff ms")
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /** Starts `dns-sd [args]`, tracked so [stop] can kill it; null if [gen] is stale or it can't start. */
    private fun spawn(gen: Int, args: List<String>): Process? {
        val p = try {
            // Via WATCH_PARENT: our end of its stdin stays open, so the OS closes it however this
            // process dies (even SIGKILL), and the watcher then kills dns-sd.
            ProcessBuilder(listOf("/bin/sh", "-c", WATCH_PARENT, "sh", dnsSd) + args).redirectErrorStream(true).start()
        } catch (e: IOException) {
            log("cannot start $dnsSd: $e")
            return null
        }
        Orphans.track(p)
        val tracked = synchronized(lock) { (generation == gen).also { if (it) processes += p } }
        if (!tracked) {
            kill(p)
            return null
        }
        return p
    }

    private fun reap(p: Process) {
        synchronized(lock) { processes -= p }
        kill(p)
        ignoring { p.inputStream.close() }
    }

    private fun kill(p: Process) {
        p.destroyForcibly()
        ignoring { p.waitFor(2, TimeUnit.SECONDS) }
        Orphans.untrack(p)
    }

    /**
     * Runs `dns-sd [args]`, feeding lines to [consume] until it returns true, the process ends or
     * [timeoutMs] passes; the process is always killed afterwards.
     */
    private suspend fun runUntil(gen: Int, args: List<String>, timeoutMs: Long, consume: (String) -> Boolean) {
        val p = spawn(gen, args) ?: return
        coroutineScope {
            val watchdog = launch { delay(timeoutMs); p.destroyForcibly() }
            try {
                val reader = p.inputStream.bufferedReader(Charsets.UTF_8)
                while (true) {
                    val line = reader.readLine() ?: break
                    if (consume(line)) break
                }
            } catch (_: IOException) {
            } finally {
                watchdog.cancel()
                reap(p)
            }
        }
    }

    private fun onBrowseLine(gen: Int, scope: CoroutineScope, selfId: String, ownInstance: String, line: String) {
        val ev = DnsSdOutput.parseBrowse(line) ?: return
        synchronized(lock) {
            if (generation != gen) return
            if (ev.added) {
                val ifs = instanceIfs.getOrPut(ev.instance) { HashSet() }
                val first = ifs.isEmpty()
                ifs += ev.ifIndex
                if (!first) return
            } else {
                val ifs = instanceIfs[ev.instance] ?: return
                ifs -= ev.ifIndex
                if (ifs.isEmpty()) {
                    instanceIfs.remove(ev.instance)
                    removeInstanceLocked(ev.instance)
                }
                return
            }
        }
        if (ev.instance == ownInstance) return
        scope.launch { resolveWithRetry(gen, ev.instance, selfId) }
    }

    private fun removeInstanceLocked(instance: String) {
        val id = instanceToId.remove(instance) ?: return
        if (instanceToId.containsValue(id)) return
        _peers.value = _peers.value.filterNot { it.advert.deviceId == id }
    }

    private fun resetBrowse(gen: Int) {
        synchronized(lock) {
            if (generation != gen) return
            instanceIfs.clear()
            instanceToId.clear()
            _peers.value = emptyList()
        }
    }

    private fun stillBrowsed(gen: Int, instance: String) =
        synchronized(lock) { generation == gen && instance in instanceIfs }

    private suspend fun resolveWithRetry(gen: Int, instance: String, selfId: String) {
        for (attempt in 1..RESOLVE_ATTEMPTS) {
            if (!stillBrowsed(gen, instance)) return
            val peer = resolve(gen, instance)
            if (peer != null) {
                if (peer.advert.deviceId == selfId) return
                synchronized(lock) {
                    if (generation != gen || instance !in instanceIfs) return
                    val old = instanceToId.put(instance, peer.advert.deviceId)
                    var list = _peers.value
                    if (old != null && old != peer.advert.deviceId && !instanceToId.containsValue(old)) {
                        list = list.filterNot { it.advert.deviceId == old }
                    }
                    _peers.value = list.upsert(peer)
                }
                return
            }
            delay(1_000L * attempt)
        }
    }

    private suspend fun resolve(gen: Int, instance: String): PeerEndpoint? {
        var reach: DnsSdOutput.Reachable? = null
        var txt: Map<String, String>? = null
        runUntil(gen, listOf("-L", instance, SERVICE, DOMAIN_DOT), RESOLVE_TIMEOUT_MS) { line ->
            val r = DnsSdOutput.parseReachable(line)
            when {
                r != null -> { reach = r; false }
                reach != null -> { txt = DnsSdOutput.parseTxt(line); true }
                else -> false
            }
        }
        val rc = reach ?: return null
        val advert = Advert.fromTxt(txt ?: return null, rc.port) ?: return null
        val host = ipv4For(gen, rc.host, rc.ifIndex) ?: return null
        return PeerEndpoint(advert, host)
    }

    private suspend fun ipv4For(gen: Int, host: String, ifIndex: Int?): String? {
        if (IPV4.matches(host)) return host
        val addrs = ArrayList<DnsSdOutput.Address>()
        runUntil(gen, listOf("-G", "v4", host), ADDR_TIMEOUT_MS) { line ->
            val a = DnsSdOutput.parseAddress(line)
            if (a != null) addrs += a
            a != null && !a.moreComing
        }
        DnsSdOutput.pickAddress(addrs, ifIndex)?.let { return it }
        if (!isCurrent(gen)) return null
        return try {
            val all = InetAddress.getAllByName(host)
            (all.firstOrNull { it is Inet4Address } ?: all.firstOrNull())?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val DNS_SD = "/usr/bin/dns-sd"

        /** True when the dns-sd tool exists, i.e. on macOS. */
        fun isAvailable(path: String = DNS_SD): Boolean = File(path).canExecute()

        /**
         * Runs `"$@"` (dns-sd and its arguments) and kills it once stdin reaches EOF, i.e. when the
         * JVM closes it or dies, then exits with its status. A dns-sd notices a dead parent only when
         * it next writes, and a registered `dns-sd -R` never writes again: without this, a SIGKILLed
         * app would leave its advert up. (A non-interactive sh gives `&` jobs /dev/null as stdin, so
         * the watcher reads the original stdin from fd 3.)
         */
        private const val WATCH_PARENT = """exec 3<&0
"${'$'}@" </dev/null &
c=${'$'}!
(read -r _ <&3; kill ${'$'}c 2>/dev/null) &
w=${'$'}!
exec 3<&-
wait ${'$'}c
s=${'$'}?
kill ${'$'}w 2>/dev/null
exit ${'$'}s"""

        private val SERVICE = SERVICE_TYPE.removeSuffix(".local.")
        private const val DOMAIN = "local"
        private const val DOMAIN_DOT = "local."
        private const val MIN_BACKOFF_MS = 500L
        private const val MAX_BACKOFF_MS = 5_000L
        private const val RESOLVE_ATTEMPTS = 3
        private const val RESOLVE_TIMEOUT_MS = 5_000L
        private const val ADDR_TIMEOUT_MS = 3_000L
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        private fun log(msg: String) = System.err.println("Mersal discovery (dns-sd): $msg")
    }
}

/**
 * Kills still-running dns-sd children when the JVM exits without [DnsSdDiscovery.stop]: a
 * `dns-sd -R` never writes after registering, so it would not notice its parent is gone and would
 * keep advertising.
 */
private object Orphans {
    private val live = ConcurrentHashMap.newKeySet<Process>()

    init {
        Runtime.getRuntime().addShutdownHook(Thread({ live.forEach(::kill) }, "dns-sd-cleanup"))
    }

    fun track(p: Process) {
        live += p
    }

    fun untrack(p: Process) {
        live -= p
    }
}

/**
 * Ends a WATCH_PARENT wrapper and its dns-sd: closing stdin makes the watcher stop dns-sd (SIGTERM,
 * so it deregisters); anything still alive after that is killed outright.
 */
private fun kill(p: Process) {
    ignoring { p.outputStream.close() }
    if (!p.waitFor(1, TimeUnit.SECONDS)) {
        p.descendants().forEach { it.destroyForcibly() }
        p.destroyForcibly()
    }
}

private inline fun ignoring(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
