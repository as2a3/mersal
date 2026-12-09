package com.aslan.mersal.discovery

import com.aslan.mersal.discovery.DnsSdOutput.Address
import com.aslan.mersal.discovery.DnsSdOutput.BrowseEvent
import com.aslan.mersal.discovery.DnsSdOutput.Reachable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Fixtures are real `/usr/bin/dns-sd` output captured on macOS. */
class DnsSdOutputTest {
    private val browse = """
        Browsing for _mersal._tcp.local.
        DATE: ---Wed 09 Dec 2026---
        23:59:10.582  ...STARTING...
        Timestamp     A/R    Flags  if Domain               Service Type         Instance Name
        23:59:10.582  Add        2  14 local.               _mersal._tcp.        redmi (7dece119)
    """.trimIndent().lines()

    @Test
    fun browseAddIsParsedAndHeadersIgnored() {
        assertEquals(listOf(BrowseEvent(true, 14, "redmi (7dece119)")), browse.mapNotNull(DnsSdOutput::parseBrowse))
    }

    @Test
    fun browseRemoveWithSpacesAndLeadingSpaceTimestamp() {
        // After midnight the timestamp is right-aligned (" 0:01:03.437").
        assertEquals(
            BrowseEvent(false, 1, "My Mac (Work) (aaaaaaaa)"),
            DnsSdOutput.parseBrowse(" 0:01:03.437  Rmv        3   1 local.               _mersal._tcp.        My Mac (Work) (aaaaaaaa)"),
        )
        assertEquals(
            BrowseEvent(true, 14, "Esc Test (x)"),
            DnsSdOutput.parseBrowse(" 0:01:03.437  Add        2  14 local.               _mersaltest._tcp.    Esc Test (x)"),
        )
    }

    @Test
    fun lookupReachableAndTxt() {
        val lookup = """
            Lookup redmi (7dece119)._mersal._tcp.local.
            DATE: ---Wed 09 Dec 2026---
            23:59:14.895  ...STARTING...
            23:59:14.895  redmi\032(7dece119)._mersal._tcp.local. can be reached at Android_TYBU95LO.local.:37845 (interface 14)
             v=1 id=7dece119-aa5f-46bd-9bea-6f3d6e48a0e1 name=redmi platform=android
        """.trimIndent().lines()
        assertEquals(listOf(Reachable("Android_TYBU95LO.local", 37845, 14)), lookup.mapNotNull(DnsSdOutput::parseReachable))
        assertEquals(
            mapOf("v" to "1", "id" to "7dece119-aa5f-46bd-9bea-6f3d6e48a0e1", "name" to "redmi", "platform" to "android"),
            DnsSdOutput.parseTxt(lookup.last()),
        )
        val advert = Advert.fromTxt(DnsSdOutput.parseTxt(lookup.last()), 37845)
        assertEquals(Advert("7dece119-aa5f-46bd-9bea-6f3d6e48a0e1", "redmi", "android", 37845), advert)
    }

    @Test
    fun lookupReachableWithFlagsSuffix() {
        assertEquals(
            Reachable("Ahmets-MacBook-Pro.local", 41234, 14),
            DnsSdOutput.parseReachable(
                " 0:01:03.437  Esc\\032Test\\032(x)._mersaltest._tcp.local. can be reached at Ahmets-MacBook-Pro.local.:41234 (interface 14) Flags: 1",
            ),
        )
        assertNull(DnsSdOutput.parseReachable("23:59:14.895  ...STARTING..."))
    }

    @Test
    fun txtEscapes() {
        assertEquals(mapOf("name" to "My Mac", "v" to "1"), DnsSdOutput.parseTxt(" name=My\\ Mac v=1"))
        // Captured: name=ab c, q=x"y, u="Ağ ş" (UTF-8 passed through), backslash printed as four.
        assertEquals(
            mapOf("name" to "ab c", "q" to "x\"y", "u" to "Ağ ş", "v" to "1"),
            DnsSdOutput.parseTxt(" name=ab\\ c q=x\\\"y u=Ağ\\ ş v=1"),
        )
        assertEquals(mapOf("name" to "a\\b"), DnsSdOutput.parseTxt(" name=a\\\\\\\\b"))
        assertEquals(mapOf("c" to "x\u0001"), DnsSdOutput.parseTxt(" c=x\\\\x01"))
        assertEquals(mapOf("flag" to "", "k" to "(v)"), DnsSdOutput.parseTxt(" flag k=\\(v\\)"))
    }

    @Test
    fun txtArgDoublesBackslash() {
        assertEquals("name=a\\\\b c", DnsSdOutput.txtArg("name", "a\\b c"))
    }

    @Test
    fun getAddrV4() {
        val g = """
            23:59:19.178  ...STARTING...
            Timestamp     A/R  Flags         IF  Hostname                               Address                                      TTL
            23:59:19.178  Add  40000002      14  Android_TYBU95LO.local.                192.168.88.149                               120
        """.trimIndent().lines()
        assertEquals(listOf(Address("192.168.88.149", 14, false)), g.mapNotNull(DnsSdOutput::parseAddress))

        val local = listOf(
            " 0:01:26.680  Add  40000003       1  Ahmets-MacBook-Pro.local.              127.0.0.1                                    4500",
            " 0:01:26.680  Add  40000002      14  Ahmets-MacBook-Pro.local.              192.168.88.138                               4500",
        ).mapNotNull(DnsSdOutput::parseAddress)
        assertEquals(listOf(Address("127.0.0.1", 1, true), Address("192.168.88.138", 14, false)), local)
        assertEquals("192.168.88.138", DnsSdOutput.pickAddress(local, 14))
        assertEquals("192.168.88.138", DnsSdOutput.pickAddress(local, null))
        assertEquals("127.0.0.1", DnsSdOutput.pickAddress(local.take(1), 14))
    }
}
