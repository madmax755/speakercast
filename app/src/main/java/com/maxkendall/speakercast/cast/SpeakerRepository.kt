package com.maxkendall.speakercast.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.maxkendall.speakercast.sonos.LanAddress
import com.maxkendall.speakercast.sonos.SonosClient
import com.maxkendall.speakercast.sonos.Speaker
import com.maxkendall.speakercast.sonos.SpeakerResolver
import com.maxkendall.speakercast.sonos.SsdpScanner
import com.maxkendall.speakercast.sonos.UrlConnectionTransport
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address

/** Finds Sonos players on the Wi-Fi network and remembers them. */
class SpeakerRepository(
    private val context: Context,
    private val network: NetworkMonitor,
    private val prefs: Prefs,
) {
    private val _speakers = MutableStateFlow(prefs.cachedSpeakers.filter { LanAddress.isLocal(it.coordinatorHost) })
    val speakers: StateFlow<List<Speaker>> = _speakers

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val mutex = Mutex()

    /**
     * A control client whose requests are pinned to the given Wi-Fi network. This is the only
     * place control connections are opened, and it refuses anything that is not a private or
     * link-local address, so the app cannot be pointed at a host on the internet.
     */
    fun clientFor(host: String, link: WifiLink? = network.wifi.value): SonosClient {
        val transport = UrlConnectionTransport(open = { url ->
            if (!LanAddress.isLocal(url.host)) throw IOException("${url.host} is not a local network address")
            link?.network?.openConnection(url) ?: url.openConnection()
        })
        return SonosClient(transport, host, DiagLog::log)
    }

    /**
     * Full discovery: SSDP, then mDNS if SSDP found nothing, plus manually added and
     * previously seen addresses (which keep working on networks that block multicast).
     * Keeps the previous list if nothing answers at all.
     */
    suspend fun refresh(): List<Speaker> = mutex.withLock {
        val link = network.wifi.value
        if (link == null) {
            DiagLog.log("Discovery skipped: no Wi-Fi")
            return _speakers.value
        }
        _scanning.value = true
        try {
            val result = withContext(Dispatchers.IO) { discover(link) }
            if (result.isNotEmpty()) {
                _speakers.value = result
                prefs.cachedSpeakers = result
            }
            DiagLog.log("Discovery: ${result.size} target(s): " + result.joinToString { "${it.name}@${it.coordinatorHost}" })
            return _speakers.value
        } finally {
            _scanning.value = false
        }
    }

    private suspend fun discover(link: WifiLink): List<Speaker> {
        val hosts = LinkedHashSet<String>()
        val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)
        val multicastLock = wifiManager?.createMulticastLock("speakercast-discovery")?.apply { setReferenceCounted(false) }
        try {
            try {
                multicastLock?.acquire()
            } catch (e: RuntimeException) {
                DiagLog.log("MulticastLock unavailable: $e")
            }
            try {
                SsdpScanner.scan(
                    localAddress = link.address,
                    bindSocket = { link.network.bindSocket(it) },
                    log = DiagLog::log,
                ).mapNotNullTo(hosts) { it.host }
            } catch (e: Exception) {
                DiagLog.log("SSDP failed: $e")
            }
            if (hosts.isEmpty()) {
                DiagLog.log("SSDP found nothing; trying mDNS")
                hosts += mdnsHosts()
            }
        } finally {
            try {
                multicastLock?.release()
            } catch (_: RuntimeException) {
            }
        }
        hosts += prefs.manualHosts
        hosts += _speakers.value.map { it.coordinatorHost }
        hosts.retainAll { host ->
            LanAddress.isLocal(host).also { if (!it) DiagLog.log("Ignoring $host: not a local network address") }
        }
        if (hosts.isEmpty()) return emptyList()
        return SpeakerResolver({ clientFor(it, link) }, DiagLog::log).resolve(hosts)
    }

    /** Adds a player by address. Returns its room name, or throws if it does not answer like a Sonos. */
    suspend fun addManualHost(host: String): String {
        if (!LanAddress.isLocal(host)) throw IOException("Not a local network address")
        val info = withContext(Dispatchers.IO) { clientFor(host).deviceInfo() }
            ?: throw IOException("Not a Sonos speaker")
        prefs.manualHosts = prefs.manualHosts + host
        refresh()
        return info.roomName
    }

    /** Browses _sonos._tcp for a few seconds and resolves what it finds (one at a time). */
    private suspend fun mdnsHosts(): Set<String> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptySet()
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                DiagLog.log("mDNS start failed: $errorCode")
                found.close()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                found.trySend(serviceInfo)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }
        try {
            nsd.discoverServices("_sonos._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: RuntimeException) {
            DiagLog.log("mDNS unavailable: $e")
            return emptySet()
        }
        val hosts = LinkedHashSet<String>()
        try {
            withTimeoutOrNull(MDNS_BROWSE_MS) {
                for (service in found) {
                    val host = withTimeoutOrNull(MDNS_RESOLVE_MS) { resolve(nsd, service) }
                    if (host != null && hosts.add(host)) DiagLog.log("mDNS: found $host")
                }
            }
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: RuntimeException) {
            }
            found.close()
        }
        return hosts
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, service: NsdServiceInfo): String? {
        val result = Channel<String?>(1)
        try {
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    result.trySend(null)
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    result.trySend((serviceInfo.host as? Inet4Address)?.hostAddress)
                }
            })
        } catch (e: RuntimeException) {
            return null
        }
        return result.receive()
    }

    companion object {
        private const val MDNS_BROWSE_MS = 3500L
        private const val MDNS_RESOLVE_MS = 1500L
    }
}
