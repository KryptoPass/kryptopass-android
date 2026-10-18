package org.kryptopass.android.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Watches Android's current default egress network, including Wi-Fi, Ethernet, and mobile. */
internal class DebugInternetNetworkMonitor(
    context: Context,
    private val onDefaultNetworkChanged: (hasInternet: Boolean) -> Unit,
) : AutoCloseable {
    private val manager = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var currentDefault: Network? = null
    private var hasInternet = false
    private var hasPublished = false
    private var addressSetFingerprint: ByteArray? = null

    fun start() {
        if (closed.get() || callback != null) return
        val connectivity = manager ?: return
        val monitor = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val changed = currentDefault != network
                currentDefault = network
                publish(capabilitiesHaveInternet(connectivity, network), networkChanged = changed)
            }

            override fun onLost(network: Network) {
                if (currentDefault == network) {
                    currentDefault = null
                    synchronized(this@DebugInternetNetworkMonitor) {
                        addressSetFingerprint?.fill(0)
                        addressSetFingerprint = null
                    }
                    publish(false, networkChanged = true)
                }
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (currentDefault == network) {
                    publish(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
                if (currentDefault == network) {
                    publish(
                        capabilitiesHaveInternet(connectivity, network),
                        addressSetChanged = updateAddressSetFingerprint(linkProperties),
                    )
                }
            }
        }
        try {
            connectivity.registerDefaultNetworkCallback(monitor)
            callback = monitor
            val active = connectivity.activeNetwork
            val changed = currentDefault != active
            currentDefault = active
            if (active != null) {
                runCatching { connectivity.getLinkProperties(active) }
                    .getOrNull()
                    ?.let(::updateAddressSetFingerprint)
            }
            publish(active?.let { capabilitiesHaveInternet(connectivity, it) } ?: false, networkChanged = changed)
        } catch (_: Exception) {
            callback = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val monitor = callback
        callback = null
        currentDefault = null
        addressSetFingerprint?.fill(0)
        addressSetFingerprint = null
        if (monitor != null) {
            try {
                manager?.unregisterNetworkCallback(monitor)
            } catch (_: Exception) {
                // The callback may already have been released by Android.
            }
        }
    }

    private fun capabilitiesHaveInternet(connectivity: ConnectivityManager, network: Network): Boolean = try {
        connectivity.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) {
        false
    }

    private fun publish(
        value: Boolean,
        networkChanged: Boolean = false,
        addressSetChanged: Boolean = false,
    ) {
        val changed = networkChanged || addressSetChanged || !hasPublished || value != hasInternet
        if (!changed) return
        hasInternet = value
        hasPublished = true
        // A new default network may have the same capability state as the old one. Still notify
        // so a disconnected peer can get a fresh bounded recovery episode after a route change.
        if (!closed.get()) mainHandler.post { if (!closed.get()) onDefaultNetworkChanged(value) }
    }

    private fun updateAddressSetFingerprint(properties: android.net.LinkProperties): Boolean {
        val addresses = properties.linkAddresses
            .map { it.address.hostAddress.orEmpty() }
            .sorted()
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(addresses.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        val changed = synchronized(this) {
            val previous = addressSetFingerprint
            val different = previous == null || !MessageDigest.isEqual(previous, bytes)
            addressSetFingerprint?.fill(0)
            addressSetFingerprint = bytes.copyOf()
            different
        }
        bytes.fill(0)
        return changed
    }
}
