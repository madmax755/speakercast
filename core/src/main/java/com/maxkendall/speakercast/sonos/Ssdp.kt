package com.maxkendall.speakercast.sonos

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI

data class SsdpResponse(
    val location: String,
    val usn: String?,
    val searchTarget: String?,
    val server: String?,
    val household: String?,
) {
    /** Host part of LOCATION, e.g. "192.168.1.20". */
    val host: String? get() = try {
        URI(location).host
    } catch (_: Exception) {
        null
    }

    /** "RINCON_XXXXXXXXXXXX01400" extracted from the USN, if present. */
    val uuid: String? get() = usn?.substringAfter("uuid:", "")?.substringBefore("::")?.takeIf { it.isNotEmpty() }

    val isSonos: Boolean
        get() = searchTarget?.contains("ZonePlayer") == true || server?.contains("Sonos", true) == true ||
            usn?.contains("RINCON_") == true
}

object Ssdp {
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val PORT = 1900
    const val ZONE_PLAYER = "urn:schemas-upnp-org:device:ZonePlayer:1"

    fun searchMessage(searchTarget: String = ZONE_PLAYER, mx: Int = 1): String =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $MULTICAST_ADDRESS:$PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: $mx\r\n" +
            "ST: $searchTarget\r\n" +
            "\r\n"

    /** Parses an M-SEARCH response (or NOTIFY); returns null unless it is a 200 with a LOCATION. */
    fun parseResponse(text: String): SsdpResponse? {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        val status = lines.firstOrNull()?.trim() ?: return null
        val isOk = status.startsWith("HTTP/1.") && status.split(' ').getOrNull(1) == "200"
        val isNotify = status.startsWith("NOTIFY ")
        if (!isOk && !isNotify) return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().uppercase()] = line.substring(colon + 1).trim()
        }
        val location = headers["LOCATION"]?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: return null
        return SsdpResponse(
            location = location,
            usn = headers["USN"],
            searchTarget = headers["ST"] ?: headers["NT"],
            server = headers["SERVER"],
            household = headers["X-RINCON-HOUSEHOLD"],
        )
    }
}

/** Sends M-SEARCH probes from a given local address and collects Sonos replies. */
object SsdpScanner {
    /**
     * @param bindSocket hook to pin the socket to a specific Android network (Wi-Fi).
     */
    fun scan(
        localAddress: InetAddress,
        timeoutMs: Int = 3000,
        bindSocket: (DatagramSocket) -> Unit = {},
        log: (String) -> Unit = {},
    ): List<SsdpResponse> {
        val found = LinkedHashMap<String, SsdpResponse>()
        val socket = MulticastSocket(null)
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(localAddress, 0))
            try {
                bindSocket(socket)
            } catch (e: Exception) {
                log("SSDP: could not pin socket to Wi-Fi: $e")
            }
            try {
                NetworkInterface.getByInetAddress(localAddress)?.let { socket.networkInterface = it }
            } catch (_: Exception) {
            }
            socket.timeToLive = 2
            socket.broadcast = true
            val payload = Ssdp.searchMessage().toByteArray(Charsets.US_ASCII)
            val targets = listOf(
                InetSocketAddress(InetAddress.getByName(Ssdp.MULTICAST_ADDRESS), Ssdp.PORT),
                InetSocketAddress(InetAddress.getByName("255.255.255.255"), Ssdp.PORT),
            )
            val start = System.nanoTime()
            val sendTimes = longArrayOf(0, 250, 700, 1500)
            var sent = 0
            val buf = ByteArray(2048)
            while (true) {
                val elapsed = (System.nanoTime() - start) / 1_000_000
                if (elapsed >= timeoutMs) break
                if (sent < sendTimes.size && elapsed >= sendTimes[sent]) {
                    for (target in targets) {
                        try {
                            socket.send(DatagramPacket(payload, payload.size, target))
                        } catch (e: Exception) {
                            if (sent == 0) log("SSDP: send to ${target.address.hostAddress} failed: $e")
                        }
                    }
                    sent++
                    continue
                }
                val nextSend = if (sent < sendTimes.size) sendTimes[sent] else timeoutMs.toLong()
                socket.soTimeout = (minOf(nextSend, timeoutMs.toLong()) - elapsed).coerceIn(1L, 500L).toInt()
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    // Once something answered, don't wait out the full window after the last probe.
                    if (found.isNotEmpty() && sent >= 3 && elapsed > 1800) break
                    continue
                }
                val response = Ssdp.parseResponse(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
                if (!response.isSonos) continue
                val key = response.uuid ?: response.location
                if (found.put(key, response) == null) log("SSDP: found ${response.location}")
            }
        } finally {
            socket.close()
        }
        return found.values.toList()
    }
}
