package com.aslan.mersal.discovery

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LanAddressTest {
    private fun ip(s: String): InetAddress = InetAddress.getByName(s)

    private fun iface(
        name: String,
        vararg addrs: String,
        up: Boolean = true,
        loopback: Boolean = false,
        pointToPoint: Boolean = false,
        virtual: Boolean = false,
        multicast: Boolean = true,
    ) = LanInterface(name, up, loopback, pointToPoint, virtual, multicast, addrs.map(::ip))

    // The machine this bug was found on: JmDNS.create() picked utun0's IPv6 link-local.
    private val macWithVpn = listOf(
        iface("lo0", "127.0.0.1", "::1", loopback = true),
        iface("utun0", "fe80::3ada:1150:1d01:401b", pointToPoint = true),
        iface("utun1", "10.8.0.2", pointToPoint = true),
        iface("awdl0", "fe80::1"),
        iface("bridge0"),
        iface("en0", "fe80::6f:a766:9664:625f", "192.168.88.138"),
    )

    @Test
    fun picksWifiIpv4OverTunnelsAndLinkLocal() {
        assertEquals(ip("192.168.88.138"), pickLanAddress(macWithVpn, routeHint = null))
    }

    @Test
    fun routeHintWinsWhenItIsAUsableLanAddress() {
        val two = macWithVpn + iface("en7", "192.168.1.20")
        assertEquals(ip("192.168.1.20"), pickLanAddress(two, routeHint = ip("192.168.1.20")))
    }

    @Test
    fun routeHintOnATunnelIsIgnored() {
        assertEquals(ip("192.168.88.138"), pickLanAddress(macWithVpn, routeHint = ip("10.8.0.2")))
    }

    @Test
    fun downOrNonMulticastInterfacesAreSkipped() {
        val list = listOf(
            iface("en0", "192.168.0.5", up = false),
            iface("en1", "192.168.0.6", multicast = false),
            iface("en2", "192.168.0.7"),
        )
        assertEquals(ip("192.168.0.7"), pickLanAddress(list, routeHint = null))
    }

    @Test
    fun noUsableInterfaceGivesNull() {
        assertNull(pickLanAddress(macWithVpn.filter { it.name != "en0" }, routeHint = null))
    }
}
