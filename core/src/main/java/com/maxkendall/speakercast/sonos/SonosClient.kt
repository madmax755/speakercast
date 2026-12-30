package com.maxkendall.speakercast.sonos

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

class HttpResult(val status: Int, val body: String)

/** The tiny slice of HTTP the Sonos control API needs; faked in unit tests. */
fun interface HttpTransport {
    @Throws(IOException::class)
    fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResult
}

/**
 * [HttpTransport] on top of HttpURLConnection. [open] lets Android route requests through
 * the Wi-Fi network explicitly (Network.openConnection) even when mobile data is the default.
 */
class UrlConnectionTransport(
    private val connectTimeoutMs: Int = 3000,
    private val readTimeoutMs: Int = 5000,
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : HttpTransport {
    override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResult {
        val connection = open(URL(url)) as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Connection", "close")
            for ((key, value) in headers) connection.setRequestProperty(key, value)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            return HttpResult(status, text)
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            // HttpURLConnection occasionally surfaces protocol problems as unchecked exceptions.
            throw IOException("HTTP request failed: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
    }
}

data class TransportInfo(val state: String, val status: String) {
    val isPlaying: Boolean get() = state == PLAYING || state == TRANSITIONING
    val isStopped: Boolean get() = state == STOPPED || state == PAUSED || state == NO_MEDIA

    companion object {
        const val PLAYING = "PLAYING"
        const val TRANSITIONING = "TRANSITIONING"
        const val STOPPED = "STOPPED"
        const val PAUSED = "PAUSED_PLAYBACK"
        const val NO_MEDIA = "NO_MEDIA_PRESENT"
    }
}

/** UPnP control of one Sonos player at [host] (port 1400). All calls block. */
class SonosClient(private val http: HttpTransport, val host: String, private val log: (String) -> Unit = {}) {
    private val base = "http://$host:$PORT"

    fun call(action: SoapAction): Map<String, String> {
        val result = http.request(
            "POST",
            base + action.service.controlPath,
            mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to action.header),
            action.envelope().toByteArray(Charsets.UTF_8),
        )
        if (result.status != 200) {
            val code = Soap.parseFaultCode(result.body)
            log("SOAP ${action.name} -> HTTP ${result.status} error=$code")
            throw SoapFaultException(action.name, code, result.status)
        }
        return Soap.parseResponse(result.body)
    }

    fun setAvTransportUri(uri: String, metadata: String) {
        call(Soap.setAvTransportUri(uri, metadata))
    }

    fun play() {
        call(Soap.play())
    }

    fun stop() {
        call(Soap.stop())
    }

    fun transportInfo(): TransportInfo {
        val r = call(Soap.getTransportInfo())
        return TransportInfo(r["CurrentTransportState"].orEmpty(), r["CurrentTransportStatus"].orEmpty())
    }

    /** URI the player currently has loaded ("" if none). */
    fun currentUri(): String = call(Soap.getMediaInfo())["CurrentURI"].orEmpty()

    fun getVolume(): Int = parseVolume(call(Soap.getVolume()))

    fun setVolume(volume: Int) {
        call(Soap.setVolume(volume))
    }

    fun getGroupVolume(): Int = parseVolume(call(Soap.getGroupVolume()))

    /** Sets the group volume, keeping the relative levels of the rooms. */
    fun setGroupVolume(volume: Int) {
        // SetGroupVolume scales relative to a snapshot of the members' volumes.
        try {
            call(Soap.snapshotGroupVolume())
        } catch (_: SoapFaultException) {
        }
        call(Soap.setGroupVolume(volume))
    }

    fun zoneGroups(): List<ZoneGroup> =
        ZoneGroupState.parse(call(Soap.getZoneGroupState())["ZoneGroupState"].orEmpty())

    fun deviceInfo(): DeviceInfo? {
        val result = http.request("GET", "$base$DESCRIPTION_PATH", emptyMap(), null)
        if (result.status != 200) throw IOException("Device description: HTTP ${result.status}")
        return DeviceDescription.parse(result.body)
    }

    companion object {
        const val PORT = 1400
        const val DESCRIPTION_PATH = "/xml/device_description.xml"

        fun parseVolume(response: Map<String, String>): Int =
            response["CurrentVolume"]?.trim()?.toIntOrNull()?.coerceIn(0, 100)
                ?: throw IOException("Volume missing from response")
    }
}

/** Builds the list of cast targets from one or more player addresses. */
class SpeakerResolver(private val clientFor: (String) -> SonosClient, private val log: (String) -> Unit = {}) {

    /**
     * Asks the first reachable host for the household topology. If topology is unavailable
     * (very large systems disable it), every reachable host is listed as its own target.
     */
    fun resolve(hosts: Collection<String>): List<Speaker> {
        val distinct = hosts.filter { it.isNotBlank() }.distinct().filter { host ->
            LanAddress.isLocal(host).also { if (!it) log("Ignoring $host: not a local network address") }
        }
        for (host in distinct) {
            val groups = try {
                clientFor(host).zoneGroups()
            } catch (e: IOException) {
                log("Topology from $host failed: ${e.message}")
                continue
            }
            val speakers = Speaker.fromGroups(groups, emptyMap())
            // (fromGroups drops any room whose advertised address is not on the local network.)
            if (speakers.isEmpty()) continue
            val models = HashMap<String, String?>()
            for (speaker in speakers) {
                if (speaker.isGroup) continue
                try {
                    models[speaker.id] = clientFor(speaker.coordinatorHost).deviceInfo()?.modelName
                } catch (_: IOException) {
                }
            }
            return Speaker.fromGroups(groups, models)
        }
        // Fallback: treat each answering player as a standalone room.
        val out = LinkedHashMap<String, Speaker>()
        for (host in distinct) {
            try {
                val info = clientFor(host).deviceInfo() ?: continue
                out[info.uuid] = Speaker(info.uuid, info.roomName, host, listOf(info.uuid), info.modelName)
            } catch (e: IOException) {
                log("Description from $host failed: ${e.message}")
            }
        }
        return out.values.sortedBy { it.name.lowercase() }
    }
}
