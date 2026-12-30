package org.kryptopass.net

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.Flow

/** The default network, and every one that has Internet. */
class AndroidNetworkNotices(private val manager: ConnectivityManager?) : NetworkNotices {
    override fun notices(): Flow<Unit> = noticesOf {
        val manager = manager ?: return@noticesOf emptyList()
        listOf(
            watch(manager) { manager.registerDefaultNetworkCallback(it) },
            watch(manager) {
                val internet = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
                manager.registerNetworkCallback(internet, it)
            },
        )
    }

    private fun watch(manager: ConnectivityManager, register: (ConnectivityManager.NetworkCallback) -> Unit): Watch {
        var changed: () -> Unit = {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = changed()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = changed()
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = changed()
        }
        return Watch(
            put = {
                changed = it
                register(callback)
            },
            remove = { manager.unregisterNetworkCallback(callback) },
        )
    }
}
