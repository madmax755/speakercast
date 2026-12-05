package com.maxkendall.speakercast.sonos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryParsingTest {

    // --- SSDP ---

    private val sonosReply =
        "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age = 1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: http://192.168.1.42:1400/xml/device_description.xml\r\n" +
            "SERVER: Linux UPnP/1.0 Sonos/80.1-55014 (ZPS14)\r\n" +
            "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n" +
            "USN: uuid:RINCON_542A1B123ABC01400::urn:schemas-upnp-org:device:ZonePlayer:1\r\n" +
            "X-RINCON-HOUSEHOLD: Sonos_abcdefghijklmnop\r\n" +
            "X-RINCON-BOOTSEQ: 12\r\n" +
            "BOOTID.UPNP.ORG: 12\r\n" +
            "\r\n"

    @Test
    fun searchMessageIsAWellFormedMSearch() {
        val message = Ssdp.searchMessage()
        val lines = message.split("\r\n")
        assertEquals("M-SEARCH * HTTP/1.1", lines[0])
        assertTrue(lines.contains("HOST: 239.255.255.250:1900"))
        assertTrue(lines.contains("MAN: \"ssdp:discover\""))
        assertTrue(lines.contains("MX: 1"))
        assertTrue(lines.contains("ST: urn:schemas-upnp-org:device:ZonePlayer:1"))
        assertTrue(message.endsWith("\r\n\r\n"))
    }

    @Test
    fun parsesSonosSearchResponse() {
        val response = Ssdp.parseResponse(sonosReply)!!
        assertEquals("http://192.168.1.42:1400/xml/device_description.xml", response.location)
        assertEquals("192.168.1.42", response.host)
        assertEquals("RINCON_542A1B123ABC01400", response.uuid)
        assertEquals("Sonos_abcdefghijklmnop", response.household)
        assertEquals(Ssdp.ZONE_PLAYER, response.searchTarget)
        assertTrue(response.isSonos)
    }

    @Test
    fun headerNamesAreCaseInsensitiveAndBareLfIsAccepted() {
        val response = Ssdp.parseResponse(
            "HTTP/1.1 200 OK\nLocation:http://10.0.0.7:1400/xml/device_description.xml\nusn: uuid:RINCON_AA::x\nServer: Sonos\n\n"
        )!!
        assertEquals("10.0.0.7", response.host)
        assertEquals("RINCON_AA", response.uuid)
        assertTrue(response.isSonos)
    }

    @Test
    fun rejectsNonResponsesAndFlagsNonSonosDevices() {
        assertNull(Ssdp.parseResponse(""))
        assertNull(Ssdp.parseResponse("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n\r\n"))
        assertNull(Ssdp.parseResponse("HTTP/1.1 404 Not Found\r\nLOCATION: http://1.2.3.4/\r\n\r\n"))
        assertNull(Ssdp.parseResponse("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n\r\n")) // no LOCATION
        assertNull(Ssdp.parseResponse("HTTP/1.1 200 OK\r\nLOCATION: ftp://1.2.3.4/x\r\n\r\n"))
        val tv = Ssdp.parseResponse(
            "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.9:8008/desc.xml\r\nSERVER: Linux/3.8 UPnP/1.0 TV/1.0\r\n" +
                "ST: upnp:rootdevice\r\nUSN: uuid:1234::upnp:rootdevice\r\n\r\n"
        )!!
        assertFalse(tv.isSonos)
        assertEquals("1234", tv.uuid)
    }

    // --- Device description ---

    private val description = """<?xml version="1.0" encoding="utf-8" ?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>
    <friendlyName>192.168.1.42 - Sonos Beam - RINCON_542A1B123ABC01400</friendlyName>
    <manufacturer>Sonos, Inc.</manufacturer>
    <modelNumber>S14</modelNumber>
    <modelDescription>Sonos Beam</modelDescription>
    <modelName>Sonos Beam</modelName>
    <softwareVersion>80.1-55014</softwareVersion>
    <serialNum>54-2A-1B-12-3A-BC:7</serialNum>
    <UDN>uuid:RINCON_542A1B123ABC01400</UDN>
    <roomName>Living Room &amp; Den</roomName>
    <displayName>Beam</displayName>
    <serviceList>
      <service><serviceType>urn:schemas-upnp-org:service:ZoneGroupTopology:1</serviceType></service>
    </serviceList>
    <deviceList>
      <device>
        <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
        <friendlyName>192.168.1.42 - Sonos Beam Media Server</friendlyName>
        <modelName>Sonos Beam</modelName>
        <UDN>uuid:RINCON_542A1B123ABC01400_MS</UDN>
      </device>
      <device>
        <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
        <UDN>uuid:RINCON_542A1B123ABC01400_MR</UDN>
      </device>
    </deviceList>
  </device>
</root>"""

    @Test
    fun parsesDeviceDescriptionOfRootDevice() {
        val info = DeviceDescription.parse(description)!!
        assertEquals("RINCON_542A1B123ABC01400", info.uuid)
        assertEquals("Living Room & Den", info.roomName)
        assertEquals("Beam", info.modelName)
    }

    @Test
    fun deviceDescriptionFallbacks() {
        val minimal = "<root><device><UDN>uuid:RINCON_1</UDN><friendlyName>Kitchen speaker</friendlyName>" +
            "<modelName>Sonos One</modelName></device></root>"
        val info = DeviceDescription.parse(minimal)!!
        assertEquals("Kitchen speaker", info.roomName)
        assertEquals("One", info.modelName)
        assertNull(DeviceDescription.parse("<root><device><roomName>x</roomName></device></root>")) // no UDN
        assertNull(DeviceDescription.parse("<root/>"))
    }

    // --- Zone group topology ---

    private val topology = """<ZoneGroupState><ZoneGroups>
<ZoneGroup Coordinator="RINCON_BEAM01400" ID="RINCON_BEAM01400:123">
  <ZoneGroupMember UUID="RINCON_BEAM01400" Location="http://192.168.1.42:1400/xml/device_description.xml" ZoneName="Living Room" Icon="" Configuration="1" SoftwareVersion="80.1" HTSatChanMapSet="RINCON_BEAM01400:LF,RF;RINCON_SUB01400:SW">
    <Satellite UUID="RINCON_SUB01400" Location="http://192.168.1.43:1400/xml/device_description.xml" ZoneName="Living Room" Invisible="1"/>
  </ZoneGroupMember>
  <ZoneGroupMember UUID="RINCON_KITCHEN01400" Location="http://192.168.1.50:1400/xml/device_description.xml" ZoneName="Kitchen"/>
</ZoneGroup>
<ZoneGroup Coordinator="RINCON_BEDL01400" ID="RINCON_BEDL01400:9">
  <ZoneGroupMember UUID="RINCON_BEDR01400" Location="http://192.168.1.61:1400/xml/device_description.xml" ZoneName="Bedroom" Invisible="1" ChannelMapSet="RINCON_BEDL01400:LF,LF;RINCON_BEDR01400:RF,RF"/>
  <ZoneGroupMember UUID="RINCON_BEDL01400" Location="http://192.168.1.60:1400/xml/device_description.xml" ZoneName="Bedroom" ChannelMapSet="RINCON_BEDL01400:LF,LF;RINCON_BEDR01400:RF,RF"/>
</ZoneGroup>
<ZoneGroup Coordinator="RINCON_BOOST01400" ID="RINCON_BOOST01400:1">
  <ZoneGroupMember UUID="RINCON_BOOST01400" Location="http://192.168.1.2:1400/xml/device_description.xml" ZoneName="BOOST" IsZoneBridge="1"/>
</ZoneGroup>
<ZoneGroup Coordinator="RINCON_OFFICE01400" ID="RINCON_OFFICE01400:4">
  <ZoneGroupMember UUID="RINCON_OFFICE01400" Location="http://192.168.1.70:1400/xml/device_description.xml" ZoneName="Office"/>
</ZoneGroup>
</ZoneGroups><VanishedDevices></VanishedDevices></ZoneGroupState>"""

    @Test
    fun parsesGroupsCoordinatorsAndMembers() {
        val groups = ZoneGroupState.parse(topology)
        assertEquals(4, groups.size)
        val living = groups[0]
        assertEquals("RINCON_BEAM01400", living.coordinatorUuid)
        assertEquals(listOf("RINCON_BEAM01400", "RINCON_KITCHEN01400"), living.members.map { it.uuid }) // satellite excluded
        assertEquals("192.168.1.42", living.coordinator!!.host)
        assertEquals("Kitchen", living.members[1].roomName)
        val bedroom = groups[1]
        assertEquals("RINCON_BEDL01400", bedroom.coordinatorUuid)
        assertTrue(bedroom.members[0].invisible)
        assertFalse(bedroom.members[1].invisible)
        assertEquals("192.168.1.60", bedroom.coordinator!!.host)
        assertTrue(groups[2].members.single().isBridge)
    }

    @Test
    fun parsesLegacyTopologyWithoutWrapperElement() {
        val legacy = """<ZoneGroups><ZoneGroup Coordinator="RINCON_A" ID="RINCON_A:1"><ZoneGroupMember UUID="RINCON_A" Location="http://10.0.0.5:1400/xml/device_description.xml" ZoneName="Den"/></ZoneGroup></ZoneGroups>"""
        val groups = ZoneGroupState.parse(legacy)
        assertEquals("RINCON_A", groups.single().coordinatorUuid)
        assertEquals("10.0.0.5", groups.single().coordinator!!.host)
        assertTrue(ZoneGroupState.parse("").isEmpty())
    }

    @Test
    fun speakersAreBuiltPerGroupWithCoordinatorFirst() {
        val speakers = Speaker.fromGroups(
            ZoneGroupState.parse(topology),
            models = mapOf("RINCON_OFFICE01400" to "One", "RINCON_BEAM01400" to "Beam"),
        )
        assertEquals(listOf("Bedroom", "Living Room + Kitchen", "Office"), speakers.map { it.name }) // sorted, no BOOST
        val living = speakers[1]
        assertEquals("RINCON_BEAM01400", living.id)
        assertEquals("192.168.1.42", living.coordinatorHost)
        assertEquals(listOf("RINCON_BEAM01400", "RINCON_KITCHEN01400"), living.memberIds)
        assertTrue(living.isGroup)
        assertNull(living.model) // model only shown for single rooms
        val bedroom = speakers[0]
        assertEquals("192.168.1.60", bedroom.coordinatorHost) // visible half of the stereo pair coordinates
        assertEquals(listOf("RINCON_BEDL01400"), bedroom.memberIds)
        assertFalse(bedroom.isGroup)
        assertEquals("One", speakers[2].model)
    }

    @Test
    fun findFollowsARoomIntoWhateverGroupItIsInNow() {
        val speakers = Speaker.fromGroups(ZoneGroupState.parse(topology))
        assertEquals("Office", Speaker.find(speakers, "RINCON_OFFICE01400")!!.name)
        // Kitchen was saved while standalone; it is now grouped under the Beam.
        val kitchen = Speaker.find(speakers, "RINCON_KITCHEN01400")!!
        assertEquals("RINCON_BEAM01400", kitchen.id)
        assertEquals("192.168.1.42", kitchen.coordinatorHost)
        assertNull(Speaker.find(speakers, "RINCON_GONE"))
        assertNull(Speaker.find(speakers, null))
    }

    @Test
    fun groupWhoseCoordinatorIsMissingIsSkipped() {
        val broken = """<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator="RINCON_X" ID="1"><ZoneGroupMember UUID="RINCON_Y" Location="http://10.0.0.9:1400/xml/device_description.xml" ZoneName="Y"/></ZoneGroup><ZoneGroup ID="2"/></ZoneGroups></ZoneGroupState>"""
        assertTrue(Speaker.fromGroups(ZoneGroupState.parse(broken)).isEmpty())
    }
}
