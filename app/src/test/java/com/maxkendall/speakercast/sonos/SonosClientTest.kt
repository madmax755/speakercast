package com.maxkendall.speakercast.sonos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SonosClientTest {

    private class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String)

    /** Scripted transport: answers by SOAP action name (or "GET <path>"). */
    private class FakeTransport(private val answers: (key: String, host: String) -> HttpResult?) : HttpTransport {
        val calls = ArrayList<Call>()
        override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResult {
            calls.add(Call(method, url, headers, body?.toString(Charsets.UTF_8).orEmpty()))
            val host = url.removePrefix("http://").substringBefore(':')
            val key = headers["SOAPACTION"]?.trim('"')?.substringAfter('#') ?: "GET ${url.substringAfter(":1400")}"
            return answers(key, host) ?: throw IOException("unreachable: $host")
        }
        val actions: List<String> get() = calls.map { it.headers["SOAPACTION"]?.trim('"')?.substringAfter('#') ?: it.method }
    }

    private fun ok(action: String, service: String = "AVTransport", inner: String = "") = HttpResult(
        200,
        """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:schemas-upnp-org:service:$service:1">$inner</u:${action}Response></s:Body></s:Envelope>"""
    )

    private fun fault(code: Int) = HttpResult(
        500,
        """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>$code</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
    )

    @Test
    fun postsSoapToTheRightEndpointWithHeaders() {
        val transport = FakeTransport { key, _ -> ok(key) }
        val client = SonosClient(transport, "192.168.1.42")
        client.setAvTransportUri("http://192.168.1.5:8090/t/stream.flac", "<DIDL-Lite/>")
        client.play()
        client.stop()

        val set = transport.calls[0]
        assertEquals("POST", set.method)
        assertEquals("http://192.168.1.42:1400/MediaRenderer/AVTransport/Control", set.url)
        assertEquals("text/xml; charset=\"utf-8\"", set.headers["Content-Type"])
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", set.headers["SOAPACTION"])
        assertTrue(set.body.contains("<CurrentURI>http://192.168.1.5:8090/t/stream.flac</CurrentURI>"))
        assertTrue(set.body.contains("<CurrentURIMetaData>&lt;DIDL-Lite/&gt;</CurrentURIMetaData>"))
        assertEquals(listOf("SetAVTransportURI", "Play", "Stop"), transport.actions)
    }

    @Test
    fun readsTransportStateMediaUriAndVolume() {
        val transport = FakeTransport { key, _ ->
            when (key) {
                "GetTransportInfo" -> ok(
                    key, inner = "<CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState>" +
                        "<CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
                )
                "GetMediaInfo" -> ok(key, inner = "<NrTracks>1</NrTracks><CurrentURI>http://a/b?x=1&amp;y=2</CurrentURI>")
                "GetVolume" -> ok(key, "RenderingControl", "<CurrentVolume>31</CurrentVolume>")
                "GetGroupVolume" -> ok(key, "GroupRenderingControl", "<CurrentVolume>18</CurrentVolume>")
                else -> ok(key)
            }
        }
        val client = SonosClient(transport, "10.0.0.2")
        val info = client.transportInfo()
        assertEquals(TransportInfo("PAUSED_PLAYBACK", "OK"), info)
        assertTrue(info.isStopped)
        assertFalse(info.isPlaying)
        assertTrue(TransportInfo("TRANSITIONING", "OK").isPlaying)
        assertTrue(TransportInfo("STOPPED", "OK").isStopped)
        assertEquals("http://a/b?x=1&y=2", client.currentUri())
        assertEquals(31, client.getVolume())
        assertEquals(18, client.getGroupVolume())
        assertEquals(
            "http://10.0.0.2:1400/MediaRenderer/GroupRenderingControl/Control", transport.calls.last().url
        )
    }

    @Test
    fun groupVolumeTakesASnapshotFirst() {
        val transport = FakeTransport { key, _ -> ok(key, "GroupRenderingControl") }
        SonosClient(transport, "10.0.0.2").setGroupVolume(40)
        assertEquals(listOf("SnapshotGroupVolume", "SetGroupVolume"), transport.actions)
        assertTrue(transport.calls[1].body.contains("<DesiredVolume>40</DesiredVolume>"))
    }

    @Test
    fun upnpErrorBecomesSoapFaultWithCode() {
        val transport = FakeTransport { _, _ -> fault(714) }
        val e = assertThrows(SoapFaultException::class.java) {
            SonosClient(transport, "10.0.0.2").setAvTransportUri("http://x/y.flac", "")
        }
        assertEquals(714, e.errorCode)
        assertEquals(500, e.httpStatus)
        assertEquals("SetAVTransportURI", e.action)
    }

    @Test
    fun nonSoapErrorPageStillFailsCleanly() {
        val transport = FakeTransport { _, _ -> HttpResult(503, "<html>Service Unavailable</html>") }
        val e = assertThrows(SoapFaultException::class.java) { SonosClient(transport, "10.0.0.2").play() }
        assertEquals(null, e.errorCode)
        assertEquals(503, e.httpStatus)
    }

    @Test
    fun zoneGroupsAreUnwrappedFromTheEscapedSoapArgument() {
        val state = """<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator="RINCON_A" ID="RINCON_A:1"><ZoneGroupMember UUID="RINCON_A" Location="http://10.0.0.5:1400/xml/device_description.xml" ZoneName="Tom &amp; Jerry"/></ZoneGroup></ZoneGroups></ZoneGroupState>"""
        val transport = FakeTransport { key, _ ->
            ok(key, "ZoneGroupTopology", "<ZoneGroupState>${XmlUtil.escape(state)}</ZoneGroupState>")
        }
        val groups = SonosClient(transport, "10.0.0.5").zoneGroups()
        assertEquals("RINCON_A", groups.single().coordinatorUuid)
        assertEquals("Tom & Jerry", groups.single().members.single().roomName)
        assertEquals("http://10.0.0.5:1400/ZoneGroupTopology/Control", transport.calls.single().url)
    }

    // --- SpeakerResolver ---

    private fun description(uuid: String, room: String, model: String) = HttpResult(
        200, "<root><device><UDN>uuid:$uuid</UDN><roomName>$room</roomName><displayName>$model</displayName></device></root>"
    )

    private val twoRooms = """<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator="RINCON_BEAM" ID="1"><ZoneGroupMember UUID="RINCON_BEAM" Location="http://192.168.1.42:1400/xml/device_description.xml" ZoneName="Living Room"/></ZoneGroup><ZoneGroup Coordinator="RINCON_ONE" ID="2"><ZoneGroupMember UUID="RINCON_ONE" Location="http://192.168.1.50:1400/xml/device_description.xml" ZoneName="Kitchen"/></ZoneGroup></ZoneGroups></ZoneGroupState>"""

    @Test
    fun resolverUsesTopologyFromFirstReachableHostAndAddsModels() {
        val transport = FakeTransport { key, host ->
            when {
                host == "192.168.1.99" -> null // stale address
                key == "GetZoneGroupState" ->
                    ok(key, "ZoneGroupTopology", "<ZoneGroupState>${XmlUtil.escape(twoRooms)}</ZoneGroupState>")
                key.startsWith("GET") && host == "192.168.1.42" -> description("RINCON_BEAM", "Living Room", "Beam")
                key.startsWith("GET") && host == "192.168.1.50" -> null // model lookup may fail harmlessly
                else -> ok(key)
            }
        }
        val speakers = SpeakerResolver({ SonosClient(transport, it) }).resolve(listOf("192.168.1.99", "192.168.1.50", "192.168.1.50"))
        assertEquals(listOf("Kitchen", "Living Room"), speakers.map { it.name })
        assertEquals("192.168.1.42", speakers[1].coordinatorHost)
        assertEquals("Beam", speakers[1].model)
        assertEquals(null, speakers[0].model)
    }

    @Test
    fun resolverFallsBackToDeviceDescriptionsWhenTopologyIsRefused() {
        val transport = FakeTransport { key, host ->
            when {
                key == "GetZoneGroupState" -> fault(501)
                key.startsWith("GET") && host == "10.0.0.5" -> description("RINCON_A", "Den", "Five")
                key.startsWith("GET") && host == "10.0.0.6" -> description("RINCON_B", "Attic", "Roam")
                else -> null
            }
        }
        val speakers = SpeakerResolver({ SonosClient(transport, it) }).resolve(listOf("10.0.0.5", "10.0.0.6", "10.0.0.7"))
        assertEquals(listOf("Attic", "Den"), speakers.map { it.name })
        assertEquals(Speaker("RINCON_A", "Den", "10.0.0.5", listOf("RINCON_A"), "Five"), speakers[1])
    }

    @Test
    fun resolverReturnsNothingWhenNobodyAnswers() {
        val transport = FakeTransport { _, _ -> null }
        assertTrue(SpeakerResolver({ SonosClient(transport, it) }).resolve(listOf("10.0.0.5", "")).isEmpty())
    }
}
