package com.maxkendall.speakercast.sonos

import com.maxkendall.speakercast.audio.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SoapTest {
    private val envelopeStart =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
    private val envelopeEnd = "</s:Body></s:Envelope>"

    /** Parses an envelope we built and returns the action element's arguments. */
    private fun arguments(action: SoapAction): Map<String, String> {
        val root = XmlUtil.parse(action.envelope()).documentElement
        assertEquals("s:Envelope", root.nodeName)
        val body = XmlUtil.children(root).single()
        assertEquals("s:Body", body.nodeName)
        val element = XmlUtil.children(body).single()
        assertEquals("u:${action.name}", element.nodeName)
        assertEquals(action.service.type, element.getAttribute("xmlns:u"))
        return XmlUtil.children(element).associate { it.nodeName to it.textContent }
    }

    @Test
    fun playEnvelopeIsExact() {
        val action = Soap.play()
        assertEquals(
            envelopeStart +
                "<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
                "<InstanceID>0</InstanceID><Speed>1</Speed></u:Play>" + envelopeEnd,
            action.envelope()
        )
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", action.header)
        assertEquals("/MediaRenderer/AVTransport/Control", action.service.controlPath)
    }

    @Test
    fun stopEnvelopeIsExact() {
        assertEquals(
            envelopeStart +
                "<u:Stop xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
                "<InstanceID>0</InstanceID></u:Stop>" + envelopeEnd,
            Soap.stop().envelope()
        )
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Stop\"", Soap.stop().header)
    }

    @Test
    fun setAvTransportUriEscapesDidlMetadataExactlyOnce() {
        val uri = "http://192.168.1.5:8090/tok/stream.flac?a=1&b=2"
        val didl = Didl.track("Tom & Jerry's <mix>", uri, "audio/flac")
        val action = Soap.setAvTransportUri(uri, didl)
        val envelope = action.envelope()

        // On the wire the metadata must be escaped text, not nested elements.
        assertTrue(envelope.contains("<CurrentURIMetaData>&lt;DIDL-Lite "))
        assertFalse(envelope.contains("<DIDL-Lite"))
        assertTrue(envelope.contains("<CurrentURI>http://192.168.1.5:8090/tok/stream.flac?a=1&amp;b=2</CurrentURI>"))

        // An XML parser recovers the original strings.
        val args = arguments(action)
        assertEquals(listOf("InstanceID", "CurrentURI", "CurrentURIMetaData"), args.keys.toList())
        assertEquals("0", args["InstanceID"])
        assertEquals(uri, args["CurrentURI"])
        assertEquals(didl, args["CurrentURIMetaData"])
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", action.header)

        // And the recovered metadata is itself well-formed DIDL with the title/URL intact.
        val item = XmlUtil.parse(args.getValue("CurrentURIMetaData")).documentElement
        assertEquals("DIDL-Lite", item.nodeName)
        assertEquals("Tom & Jerry's <mix>", XmlUtil.firstText(item, "title"))
        val res = XmlUtil.descendants(item, "res").single()
        assertEquals(uri, res.textContent)
        assertEquals("http-get:*:audio/flac:*", res.getAttribute("protocolInfo"))
        assertEquals("object.item.audioItem.musicTrack", XmlUtil.firstText(item, "class"))
    }

    @Test
    fun radioDidlMatchesSonosConventions() {
        val didl = Didl.radio("Speakercast")
        val root = XmlUtil.parse(didl).documentElement
        assertEquals("urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/", root.getAttribute("xmlns"))
        val item = XmlUtil.descendants(root, "item").single()
        assertEquals("R:0/0/0", item.getAttribute("id"))
        assertEquals("R:0/0", item.getAttribute("parentID"))
        assertEquals("object.item.audioItem.audioBroadcast", XmlUtil.firstText(root, "class"))
        assertEquals("SA_RINCON65031_", XmlUtil.firstText(root, "desc"))
        assertEquals("Speakercast", XmlUtil.firstText(root, "title"))
    }

    @Test
    fun volumeEnvelopes() {
        val set = Soap.setVolume(37)
        assertEquals(
            envelopeStart +
                "<u:SetVolume xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\">" +
                "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>37</DesiredVolume>" +
                "</u:SetVolume>" + envelopeEnd,
            set.envelope()
        )
        assertEquals("/MediaRenderer/RenderingControl/Control", set.service.controlPath)
        assertEquals("100", arguments(Soap.setVolume(250))["DesiredVolume"])
        assertEquals("0", arguments(Soap.setVolume(-3))["DesiredVolume"])

        val get = Soap.getVolume()
        assertEquals(mapOf("InstanceID" to "0", "Channel" to "Master"), arguments(get))
        assertEquals("\"urn:schemas-upnp-org:service:RenderingControl:1#GetVolume\"", get.header)

        val group = Soap.setGroupVolume(12)
        assertEquals(mapOf("InstanceID" to "0", "DesiredVolume" to "12"), arguments(group))
        assertEquals("/MediaRenderer/GroupRenderingControl/Control", group.service.controlPath)
        assertEquals("\"urn:schemas-upnp-org:service:GroupRenderingControl:1#SetGroupVolume\"", group.header)
    }

    @Test
    fun topologyAndInfoEnvelopes() {
        val topology = Soap.getZoneGroupState()
        assertEquals("/ZoneGroupTopology/Control", topology.service.controlPath)
        assertEquals("\"urn:schemas-upnp-org:service:ZoneGroupTopology:1#GetZoneGroupState\"", topology.header)
        assertTrue(arguments(topology).isEmpty())
        assertEquals(mapOf("InstanceID" to "0"), arguments(Soap.getTransportInfo()))
        assertEquals(mapOf("InstanceID" to "0"), arguments(Soap.getMediaInfo()))
    }

    @Test
    fun parsesGetVolumeResponse() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:GetVolumeResponse xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1"><CurrentVolume>23</CurrentVolume></u:GetVolumeResponse></s:Body></s:Envelope>"""
        val response = Soap.parseResponse(xml)
        assertEquals(mapOf("CurrentVolume" to "23"), response)
        assertEquals(23, SonosClient.parseVolume(response))
        assertEquals(100, SonosClient.parseVolume(mapOf("CurrentVolume" to " 140 ")))
        assertThrows(IOException::class.java) { SonosClient.parseVolume(emptyMap()) }
    }

    @Test
    fun parsesTransportInfoAndEscapedPayloads() {
        val xml = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><CurrentTransportState>PLAYING</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed></u:GetTransportInfoResponse></s:Body></s:Envelope>"""
        val response = Soap.parseResponse(xml)
        assertEquals("PLAYING", response["CurrentTransportState"])
        assertEquals("OK", response["CurrentTransportStatus"])

        val media = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetMediaInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><NrTracks>1</NrTracks><CurrentURI>x-rincon-mp3radio://10.0.0.2:8090/t/stream.aac?a=1&amp;b=2</CurrentURI><CurrentURIMetaData>&lt;DIDL-Lite&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData></u:GetMediaInfoResponse></s:Body></s:Envelope>"""
        val mediaResponse = Soap.parseResponse(media)
        assertEquals("x-rincon-mp3radio://10.0.0.2:8090/t/stream.aac?a=1&b=2", mediaResponse["CurrentURI"])
        assertEquals("<DIDL-Lite></DIDL-Lite>", mediaResponse["CurrentURIMetaData"])
    }

    @Test
    fun emptyActionResponseParsesToEmptyMap() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:PlayResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"></u:PlayResponse></s:Body></s:Envelope>"""
        assertTrue(Soap.parseResponse(xml).isEmpty())
    }

    @Test
    fun parsesUpnpFaultCode() {
        val fault = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>714</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
        assertEquals(714, Soap.parseFaultCode(fault))
        assertNull(Soap.parseFaultCode("not xml at all"))
        assertNull(Soap.parseFaultCode("<a><b/></a>"))
        assertThrows(IOException::class.java) { Soap.parseResponse(fault) }
        assertThrows(IOException::class.java) { Soap.parseResponse("<html>busy</html>") }
        assertThrows(IOException::class.java) { Soap.parseResponse("") }
    }

    @Test
    fun xmlEscapeCoversAllSpecials() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;Tom &amp; Jerry&apos;s&lt;/a&gt;", XmlUtil.escape("<a href=\"x\">Tom & Jerry's</a>"))
        assertEquals("plain ünïcode ✓", XmlUtil.escape("plain ünïcode ✓"))
    }

    @Test
    fun castUriPerFormat() {
        val flac = CastUri.build(StreamFormat.FLAC, "192.168.1.5", 8090, "/tok/stream.flac")
        assertEquals("http://192.168.1.5:8090/tok/stream.flac", flac.uri)
        assertTrue(flac.metadata.contains("protocolInfo=\"http-get:*:audio/flac:*\""))
        assertTrue(flac.metadata.contains("object.item.audioItem.musicTrack"))

        val wav = CastUri.build(StreamFormat.WAV, "192.168.1.5", 8091, "/tok/stream.wav")
        assertEquals("http://192.168.1.5:8091/tok/stream.wav", wav.uri)
        assertTrue(wav.metadata.contains("http-get:*:audio/wav:*"))

        val aac = CastUri.build(StreamFormat.AAC, "192.168.1.5", 8090, "/tok/stream.aac")
        assertEquals("x-rincon-mp3radio://192.168.1.5:8090/tok/stream.aac", aac.uri)
        assertTrue(aac.metadata.contains("object.item.audioItem.audioBroadcast"))
        // All metadata documents must be well-formed XML.
        listOf(flac, wav, aac).forEach { XmlUtil.parse(it.metadata) }

        assertTrue(CastUri.isOurs("x-rincon-mp3radio://192.168.1.5:8090/tok/stream.aac", "tok"))
        assertTrue(CastUri.isOurs("http://192.168.1.5:8090/tok/stream.flac", "tok"))
        assertFalse(CastUri.isOurs("x-sonos-htastream:RINCON_123:spdif", "tok"))
        assertFalse(CastUri.isOurs("", "tok"))
    }
}
