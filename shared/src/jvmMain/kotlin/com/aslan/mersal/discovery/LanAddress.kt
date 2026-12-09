package com.aslan.mersal.discovery

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** Snapshot of one network interface, so the choice below is testable without real hardware. */
internal data class LanInterface(
    val name: String,
    val up: Boolean,
    val loopback: Boolean,
    val pointToPoint: Boolean,
    val virtual: Boolean,
    val multicast: Boolean,
    val addresses: List<InetAddress>,
)

// Tunnels (VPNs), Apple peer-to-peer links and bridges: never the LAN the phone is on.
private val NON_LAN_PREFIXES = listOf("utun", "tun", "tap", "ppp", "ipsec", "awdl", "llw", "anpi", "bridge", "docker", "veth", "vmnet", "vboxnet")

/**
 * Picks the address mDNS should bind to: a private IPv4 on a real, up, multicast-capable interface.
 * [routeHint] (the address the OS would use for local multicast) wins when it is one of those.
 *
 * Needed because `JmDNS.create()` without an address follows `InetAddress.getLocalHost()`, which on
 * macOS is often 127.0.0.1, and then falls back to the first interface it finds — e.g. a VPN tunnel's
 * IPv6 link-local — making the desktop invisible on the Wi-Fi network.
 */
internal fun pickLanAddress(interfaces: List<LanInterface>, routeHint: InetAddress?): InetAddress? {
    val usable = interfaces
        .filter { it.up && it.multicast && !it.loopback && !it.pointToPoint && !it.virtual }
        .filter { i -> NON_LAN_PREFIXES.none { i.name.startsWith(it) } }
        .flatMap { it.addresses }
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
    if (routeHint != null && routeHint in usable) return routeHint
    return usable.firstOrNull { it.isSiteLocalAddress } ?: usable.firstOrNull()
}

/** The LAN address for mDNS on this machine, or null to let JmDNS choose. Never throws. */
fun lanBindAddress(): InetAddress? = runCatching {
    pickLanAddress(systemInterfaces(), multicastRouteAddress())
}.getOrNull()

private fun systemInterfaces(): List<LanInterface> =
    NetworkInterface.getNetworkInterfaces().toList().mapNotNull { ni ->
        runCatching {
            LanInterface(
                name = ni.name,
                up = ni.isUp,
                loopback = ni.isLoopback,
                pointToPoint = ni.isPointToPoint,
                virtual = ni.isVirtual,
                multicast = ni.supportsMulticast(),
                addresses = ni.inetAddresses.toList(),
            )
        }.getOrNull()
    }

/** Local address of the route to the mDNS group. A UDP connect sends no packets. */
private fun multicastRouteAddress(): InetAddress? = runCatching {
    DatagramSocket().use { s ->
        s.connect(InetSocketAddress(InetAddress.getByName("224.0.0.251"), 5353))
        s.localAddress?.takeUnless { it.isAnyLocalAddress }
    }
}.getOrNull()
