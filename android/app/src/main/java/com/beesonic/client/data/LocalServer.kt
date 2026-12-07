package com.beesonic.client.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

internal class LocalServer(context: Context, prefs: Prefs, scope: CoroutineScope) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networkChanges = MutableStateFlow(0)
    val candidate = combine(prefs.localAddresses, networkChanges) { address, _ -> onWifiSubnet(address) }
        .stateIn(scope, SharingStarted.Eagerly, onWifiSubnet(prefs.localAddress))

    init {
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = changed()
            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = changed()
            private fun changed() = networkChanges.update { it + 1 }
        })
    }

    private fun onWifiSubnet(address: String): String? {
        val host = address.toHttpUrlOrNull()?.host?.let(::privateIpv4) ?: return null
        val network = connectivity.activeNetwork ?: return null
        if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        val links = connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
        return address.takeIf { links.any { link -> link.prefixLength > 0 && IpPrefix(link.address, link.prefixLength).contains(host) } }
    }

    companion object {
        fun normalize(input: String): String? {
            val address = input.trim()
            if (address.isEmpty()) return ""
            val url = (if ("://" in address) address else "http://$address").toHttpUrlOrNull() ?: return null
            if (privateIpv4(url.host) == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null) return null
            return url.toString().trimEnd('/')
        }

        private fun privateIpv4(host: String): InetAddress? {
            val values = host.split('.').map { it.toIntOrNull()?.takeIf { octet -> octet in 0..255 } ?: return null }
            if (values.size != 4) return null
            val (first, second) = values
            if (first != 10 && !(first == 172 && second in 16..31) && !(first == 192 && second == 168)) return null
            return InetAddress.getByAddress(values.map { it.toByte() }.toByteArray())
        }
    }
}
