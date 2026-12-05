package com.maxkendall.speakercast.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.maxkendall.speakercast.util.DiagLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address

/** The Wi-Fi network we stream over and our IPv4 address on it. */
data class WifiLink(val network: Network, val address: Inet4Address) {
    val hostAddress: String get() = address.hostAddress ?: ""
}

/**
 * Tracks the Wi-Fi network independently of what Android considers the "default" network,
 * so casting keeps working on Wi-Fi without internet or while mobile data is preferred.
 */
class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val links = LinkedHashMap<Network, WifiLink>()
    private val _wifi = MutableStateFlow<WifiLink?>(null)
    val wifi: StateFlow<WifiLink?> = _wifi

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val address = linkProperties.linkAddresses
                .map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            update {
                if (address != null) links[network] = WifiLink(network, address) else links.remove(network)
            }
        }

        override fun onLost(network: Network) {
            update { links.remove(network) }
        }
    }

    private fun update(change: () -> Unit) {
        synchronized(links) {
            change()
            val current = _wifi.value
            // Stay on the current network while it exists (phones may hold two Wi-Fi links).
            val next = current?.let { links[it.network] } ?: links.values.firstOrNull()
            if (next != current) {
                DiagLog.log("Wi-Fi: " + (next?.hostAddress ?: "disconnected"))
                _wifi.value = next
            }
        }
    }

    fun start() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            connectivity.registerNetworkCallback(request, callback)
        } catch (e: RuntimeException) {
            DiagLog.log("Could not watch Wi-Fi state: $e")
        }
    }
}
