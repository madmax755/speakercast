package com.maxkendall.speakercast.sonos

import java.io.IOException

enum class SonosService(val type: String, val controlPath: String) {
    AV_TRANSPORT("urn:schemas-upnp-org:service:AVTransport:1", "/MediaRenderer/AVTransport/Control"),
    RENDERING_CONTROL(
        "urn:schemas-upnp-org:service:RenderingControl:1", "/MediaRenderer/RenderingControl/Control"
    ),
    GROUP_RENDERING_CONTROL(
        "urn:schemas-upnp-org:service:GroupRenderingControl:1", "/MediaRenderer/GroupRenderingControl/Control"
    ),
    ZONE_GROUP_TOPOLOGY("urn:schemas-upnp-org:service:ZoneGroupTopology:1", "/ZoneGroupTopology/Control"),
}

data class SoapAction(val service: SonosService, val name: String, val arguments: List<Pair<String, String>>) {
    /** Value for the SOAPACTION HTTP header (including the mandatory quotes). */
    val header: String get() = "\"${service.type}#$name\""

    fun envelope(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
        append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
        append("<s:Body>")
        append("<u:").append(name).append(" xmlns:u=\"").append(service.type).append("\">")
        for ((key, value) in arguments) {
            append('<').append(key).append('>').append(XmlUtil.escape(value)).append("</").append(key).append('>')
        }
        append("</u:").append(name).append('>')
        append("</s:Body></s:Envelope>")
    }
}

/** A UPnP error returned by the speaker (HTTP 500 + SOAP fault). */
class SoapFaultException(val action: String, val errorCode: Int?, val httpStatus: Int) :
    IOException("Sonos rejected $action (UPnP error ${errorCode ?: "unknown"}, HTTP $httpStatus)")

object Soap {
    /** Output arguments of a successful action response, by name. */
    fun parseResponse(xml: String): Map<String, String> {
        val root = XmlUtil.parse(xml).documentElement
        val body = XmlUtil.descendants(root, "Body").firstOrNull() ?: throw IOException("SOAP response without Body")
        val response = XmlUtil.children(body).firstOrNull() ?: return emptyMap()
        if (XmlUtil.localName(response) == "Fault") throw IOException("SOAP fault")
        return XmlUtil.children(response).associate { XmlUtil.localName(it) to (it.textContent ?: "") }
    }

    /** UPnP error code inside a SOAP fault, or null if [xml] is not a parseable fault. */
    fun parseFaultCode(xml: String): Int? = try {
        XmlUtil.firstText(XmlUtil.parse(xml).documentElement, "errorCode")?.toIntOrNull()
    } catch (_: IOException) {
        null
    }

    // --- Action builders -------------------------------------------------------------------

    private val instance = "InstanceID" to "0"

    fun setAvTransportUri(uri: String, metadata: String) = SoapAction(
        SonosService.AV_TRANSPORT, "SetAVTransportURI",
        listOf(instance, "CurrentURI" to uri, "CurrentURIMetaData" to metadata)
    )

    fun play() = SoapAction(SonosService.AV_TRANSPORT, "Play", listOf(instance, "Speed" to "1"))

    fun stop() = SoapAction(SonosService.AV_TRANSPORT, "Stop", listOf(instance))

    fun getTransportInfo() = SoapAction(SonosService.AV_TRANSPORT, "GetTransportInfo", listOf(instance))

    fun getMediaInfo() = SoapAction(SonosService.AV_TRANSPORT, "GetMediaInfo", listOf(instance))

    fun getVolume() = SoapAction(
        SonosService.RENDERING_CONTROL, "GetVolume", listOf(instance, "Channel" to "Master")
    )

    fun setVolume(volume: Int) = SoapAction(
        SonosService.RENDERING_CONTROL, "SetVolume",
        listOf(instance, "Channel" to "Master", "DesiredVolume" to volume.coerceIn(0, 100).toString())
    )

    fun getGroupVolume() = SoapAction(SonosService.GROUP_RENDERING_CONTROL, "GetGroupVolume", listOf(instance))

    fun snapshotGroupVolume() =
        SoapAction(SonosService.GROUP_RENDERING_CONTROL, "SnapshotGroupVolume", listOf(instance))

    fun setGroupVolume(volume: Int) = SoapAction(
        SonosService.GROUP_RENDERING_CONTROL, "SetGroupVolume",
        listOf(instance, "DesiredVolume" to volume.coerceIn(0, 100).toString())
    )

    fun getZoneGroupState() = SoapAction(SonosService.ZONE_GROUP_TOPOLOGY, "GetZoneGroupState", emptyList())
}
