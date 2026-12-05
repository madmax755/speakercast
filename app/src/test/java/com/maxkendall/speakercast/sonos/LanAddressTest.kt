package com.maxkendall.speakercast.sonos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressTest {
    @Test
    fun privateAndLinkLocalRangesAreLocal() {
        for (host in listOf(
            "10.0.0.1", "10.255.255.254", "10.0.2.2",
            "172.16.0.1", "172.31.255.254", "172.20.10.5",
            "192.168.0.1", "192.168.1.50", "192.168.255.254",
            "169.254.0.1", "169.254.77.3",
        )) assertTrue(host, LanAddress.isLocal(host))
    }

    @Test
    fun publicAndSpecialAddressesAreNotLocal() {
        for (host in listOf(
            "8.8.8.8", "1.2.3.4", "9.255.255.255", "11.0.0.1",
            "172.15.255.255", "172.32.0.1", "192.167.1.1", "192.169.1.1",
            "169.253.1.1", "169.255.1.1",
            "100.64.0.1", // carrier-grade NAT is deliberately not treated as local
            "127.0.0.1", "0.0.0.0", "224.0.0.251", "255.255.255.255",
        )) assertFalse(host, LanAddress.isLocal(host))
    }

    @Test
    fun onlyLiteralIpv4IsAccepted() {
        for (host in listOf(
            "", " ", "speaker.local", "example.com", "192.168.1", "192.168.1.1.1", "192.168.1.256",
            "192.168.1.-1", "192.168.1.1 ", "0xC0.0xA8.1.1", "3232235777", "fe80::1", "[fe80::1]", "10.0.0.1:1400",
        )) assertFalse(host, LanAddress.isLocal(host))
        assertFalse(LanAddress.isLocal(null))
        assertNull(LanAddress.parseIpv4("1.2.3"))
        assertEquals(listOf(192, 168, 1, 50), LanAddress.parseIpv4("192.168.1.50")?.toList())
    }

    @Test
    fun resolverNeverContactsNonLocalHosts() {
        val contacted = ArrayList<String>()
        val resolver = SpeakerResolver({ host ->
            contacted += host
            SonosClient(object : HttpTransport {
                override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?) =
                    HttpResult(500, "")
            }, host)
        })
        assertTrue(resolver.resolve(listOf("8.8.8.8", "example.com", "192.168.1.20")).isEmpty())
        assertEquals(setOf("192.168.1.20"), contacted.toSet())
    }

    @Test
    fun topologyEntriesAtNonLocalAddressesAreDropped() {
        val groups = ZoneGroupState.parse(
            """<ZoneGroupState><ZoneGroups>""" +
                """<ZoneGroup Coordinator="A" ID="1"><ZoneGroupMember UUID="A" Location="http://192.168.1.42:1400/x" ZoneName="Living Room"/></ZoneGroup>""" +
                """<ZoneGroup Coordinator="B" ID="2"><ZoneGroupMember UUID="B" Location="http://203.0.113.9:1400/x" ZoneName="Elsewhere"/></ZoneGroup>""" +
                """<ZoneGroup Coordinator="C" ID="3"><ZoneGroupMember UUID="C" Location="http://speaker.example.com:1400/x" ZoneName="Named"/></ZoneGroup>""" +
                """</ZoneGroups></ZoneGroupState>"""
        )
        assertEquals(listOf("Living Room"), Speaker.fromGroups(groups).map { it.name })
    }
}
