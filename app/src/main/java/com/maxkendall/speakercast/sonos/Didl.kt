package com.maxkendall.speakercast.sonos

/** DIDL-Lite metadata documents passed (XML-escaped) in SetAVTransportURI. */
object Didl {
    private const val NAMESPACES =
        "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
            "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""

    /**
     * Metadata for an internet-radio style stream (used with x-rincon-mp3radio:// URIs).
     * This is the shape Sonos itself uses for TuneIn stations; the title is what the
     * Sonos app shows as the station name.
     */
    fun radio(title: String): String =
        "<DIDL-Lite $NAMESPACES>" +
            "<item id=\"R:0/0/0\" parentID=\"R:0/0\" restricted=\"true\">" +
            "<dc:title>${XmlUtil.escape(title)}</dc:title>" +
            "<upnp:class>object.item.audioItem.audioBroadcast</upnp:class>" +
            "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">" +
            "SA_RINCON65031_</desc>" +
            "</item></DIDL-Lite>"

    /** Metadata for a plain HTTP resource of a given MIME type (standard UPnP/DLNA shape). */
    fun track(title: String, url: String, mimeType: String): String =
        "<DIDL-Lite $NAMESPACES>" +
            "<item id=\"1\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>${XmlUtil.escape(title)}</dc:title>" +
            "<dc:creator>Speakercast</dc:creator>" +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mimeType:*\">${XmlUtil.escape(url)}</res>" +
            "</item></DIDL-Lite>"
}
