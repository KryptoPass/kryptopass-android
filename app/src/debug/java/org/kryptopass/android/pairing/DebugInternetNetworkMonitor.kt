package org.kryptopass.android.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Watches the app default route and non-VPN Internet networks as recovery hints. */
internal class DebugInternetNetworkMonitor(
    context: Context,
    private val onDefaultNetworkChanged: (hasInternet: Boolean) -> Unit,
) : AutoCloseable {
    private val manager = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private val stateLock = Any()
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null
    private var physicalCallback: ConnectivityManager.NetworkCallback? = null
    private var currentDefault: Network? = null
    private var defaultCapabilitiesReady = false
    private var defaultHasInternet = false
    private var defaultIsVpn = false
    private val physicalInternetNetworks = LinkedHashSet<Network>()
    private val physicalAddressFingerprints = LinkedHashMap<Network, ByteArray>()
    private var physicalTrackingAvailable = false
    private var hasInternet = false
    private var hasPublished = false
    private var defaultAddressSetFingerprint: ByteArray? = null

    fun start() {
        synchronized(lifecycleLock) {
            if (closed.get() || defaultCallback != null || physicalCallback != null) return
            val connectivity = manager ?: return

            var registeredPhysicalCallback: ConnectivityManager.NetworkCallback? = null
            try {
                val monitor = physicalNetworkCallback()
                connectivity.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build(),
                    monitor,
                    mainHandler,
                )
                registeredPhysicalCallback = monitor
                physicalCallback = monitor
                synchronized(stateLock) {
                    // Seed while holding the same lock used by callbacks. Any callback queued during
                    // this query is applied afterward, so a concurrent route change cannot be lost.
                    // allNetworks is retained here for the API 28 debug bootstrap path.
                    @Suppress("DEPRECATION")
                    val currentNetworks = connectivity.allNetworks.toList()
                    val currentInternetNetworks = currentNetworks.filterTo(LinkedHashSet()) { network ->
                        runCatching { connectivity.getNetworkCapabilities(network) }
                            .getOrNull()
                            ?.let(::isNonVpnInternetNetwork) == true
                    }
                    removeStalePhysicalFingerprintsLocked(currentInternetNetworks)
                    physicalInternetNetworks.clear()
                    physicalInternetNetworks.addAll(currentInternetNetworks)
                    physicalTrackingAvailable = true
                }
            } catch (_: Exception) {
                // If the additional observer is unavailable, the default-route signal remains useful.
                registeredPhysicalCallback?.let { monitor ->
                    runCatching { connectivity.unregisterNetworkCallback(monitor) }
                }
                physicalCallback = null
                synchronized(stateLock) {
                    physicalTrackingAvailable = false
                    physicalInternetNetworks.clear()
                    clearPhysicalFingerprintsLocked()
                }
            }

            var registeredDefaultCallback: ConnectivityManager.NetworkCallback? = null
            try {
                val monitor = defaultNetworkCallback()
                connectivity.registerDefaultNetworkCallback(monitor, mainHandler)
                registeredDefaultCallback = monitor
                defaultCallback = monitor
                seedDefaultNetwork(connectivity)
            } catch (_: Exception) {
                registeredDefaultCallback?.let { monitor ->
                    runCatching { connectivity.unregisterNetworkCallback(monitor) }
                }
                defaultCallback = null
                synchronized(stateLock) {
                    currentDefault = null
                    defaultCapabilitiesReady = false
                    defaultHasInternet = false
                    defaultIsVpn = false
                    clearDefaultFingerprintLocked()
                }
            }
            publish()
        }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            if (!closed.compareAndSet(false, true)) return
            val default = defaultCallback
            val physical = physicalCallback
            defaultCallback = null
            physicalCallback = null
            synchronized(stateLock) {
                currentDefault = null
                defaultCapabilitiesReady = false
                defaultHasInternet = false
                defaultIsVpn = false
                physicalInternetNetworks.clear()
                physicalTrackingAvailable = false
                clearPhysicalFingerprintsLocked()
                clearDefaultFingerprintLocked()
            }
            listOfNotNull(default, physical).forEach { monitor ->
                try {
                    manager?.unregisterNetworkCallback(monitor)
                } catch (_: Exception) {
                    // Android may already have released a callback after a registration failure.
                }
            }
        }
    }

    private fun physicalNetworkCallback() = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (closed.get()) return
            val added = synchronized(stateLock) { physicalInternetNetworks.add(network) }
            if (added) publish(physicalNetworkChanged = true)
        }

        override fun onLost(network: Network) {
            if (closed.get()) return
            val removed = synchronized(stateLock) {
                physicalAddressFingerprints.remove(network)?.fill(0)
                physicalInternetNetworks.remove(network)
            }
            if (removed) publish(physicalNetworkChanged = true)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (closed.get()) return
            val eligible = isNonVpnInternetNetwork(capabilities)
            val changed = synchronized(stateLock) {
                if (eligible) {
                    physicalInternetNetworks.add(network)
                } else {
                    physicalAddressFingerprints.remove(network)?.fill(0)
                    physicalInternetNetworks.remove(network)
                }
            }
            if (changed) publish(physicalNetworkChanged = true)
        }

        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
            if (closed.get()) return
            val eligible = synchronized(stateLock) { network in physicalInternetNetworks }
            if (eligible && updatePhysicalAddressFingerprint(network, properties)) {
                publish(addressSetChanged = true)
            }
        }
    }

    private fun defaultNetworkCallback() =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (closed.get()) return
                val changed = synchronized(stateLock) {
                    val different = currentDefault != network
                    currentDefault = network
                    defaultCapabilitiesReady = false
                    defaultHasInternet = false
                    defaultIsVpn = false
                    if (different) clearDefaultFingerprintLocked()
                    different
                }
                publish(networkChanged = changed)
            }

            override fun onLost(network: Network) {
                if (closed.get()) return
                val changed = synchronized(stateLock) {
                    if (currentDefault != network) {
                        false
                    } else {
                        currentDefault = null
                        defaultCapabilitiesReady = false
                        defaultHasInternet = false
                        defaultIsVpn = false
                        clearDefaultFingerprintLocked()
                        true
                    }
                }
                if (changed) publish(networkChanged = true)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (closed.get()) return
                val changed = synchronized(stateLock) {
                    if (currentDefault != network) {
                        false
                    } else {
                        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        val isVpn = isVpnNetwork(capabilities)
                        val different = !defaultCapabilitiesReady || defaultHasInternet != hasInternet || defaultIsVpn != isVpn
                        defaultCapabilitiesReady = true
                        defaultHasInternet = hasInternet
                        defaultIsVpn = isVpn
                        different
                    }
                }
                if (changed) publish(networkChanged = true)
            }

            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
                if (closed.get()) return
                val changed = synchronized(stateLock) {
                    currentDefault == network && updateDefaultAddressFingerprintLocked(properties)
                }
                if (changed) publish(addressSetChanged = true)
            }
        }

    private fun seedDefaultNetwork(connectivity: ConnectivityManager) {
        synchronized(stateLock) {
            // This snapshot runs outside NetworkCallback methods, avoiding stale synchronous
            // ConnectivityManager reads from inside an ordered callback sequence.
            val active = runCatching { connectivity.activeNetwork }.getOrNull()
            val capabilities = active?.let { network ->
                runCatching { connectivity.getNetworkCapabilities(network) }.getOrNull()
            }
            val properties = active?.let { network ->
                runCatching { connectivity.getLinkProperties(network) }.getOrNull()
            }
            currentDefault = active
            defaultCapabilitiesReady = capabilities != null
            defaultHasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            defaultIsVpn = capabilities?.let(::isVpnNetwork) == true
            if (properties != null) updateDefaultAddressFingerprintLocked(properties)
        }
    }

    private fun publish(
        networkChanged: Boolean = false,
        addressSetChanged: Boolean = false,
        physicalNetworkChanged: Boolean = false,
    ) {
        val value: Boolean
        val changed: Boolean
        synchronized(stateLock) {
            val defaultIsUsable = defaultCapabilitiesReady && defaultHasInternet
            value = defaultIsUsable &&
                (!defaultIsVpn || !physicalTrackingAvailable || physicalInternetNetworks.isNotEmpty())
            changed = networkChanged || addressSetChanged || physicalNetworkChanged ||
                !hasPublished || value != hasInternet
            if (!changed) return
            hasInternet = value
            hasPublished = true
        }
        if (!closed.get()) mainHandler.post { if (!closed.get()) onDefaultNetworkChanged(value) }
    }

    private fun updatePhysicalAddressFingerprint(
        network: Network,
        properties: android.net.LinkProperties,
    ): Boolean {
        val bytes = addressFingerprint(properties)
        val changed = synchronized(stateLock) {
            if (network !in physicalInternetNetworks) {
                false
            } else {
                val previous = physicalAddressFingerprints.put(network, bytes.copyOf())
                val different = previous != null && !MessageDigest.isEqual(previous, bytes)
                previous?.fill(0)
                different
            }
        }
        bytes.fill(0)
        return changed
    }

    private fun updateDefaultAddressFingerprintLocked(properties: android.net.LinkProperties): Boolean {
        val bytes = addressFingerprint(properties)
        val previous = defaultAddressSetFingerprint
        val changed = previous != null && !MessageDigest.isEqual(previous, bytes)
        previous?.fill(0)
        defaultAddressSetFingerprint = bytes.copyOf()
        bytes.fill(0)
        return changed
    }

    private fun addressFingerprint(properties: android.net.LinkProperties): ByteArray {
        val addresses = properties.linkAddresses
            .map { it.address.hostAddress.orEmpty() }
            .sorted()
        return MessageDigest.getInstance("SHA-256")
            .digest(addresses.joinToString("\u0000").toByteArray(Charsets.UTF_8))
    }

    private fun removeStalePhysicalFingerprintsLocked(networks: Set<Network>) {
        val stale = physicalAddressFingerprints.keys.filter { it !in networks }
        stale.forEach { physicalAddressFingerprints.remove(it)?.fill(0) }
    }

    private fun clearPhysicalFingerprintsLocked() {
        physicalAddressFingerprints.values.forEach { it.fill(0) }
        physicalAddressFingerprints.clear()
    }

    private fun clearDefaultFingerprintLocked() {
        defaultAddressSetFingerprint?.fill(0)
        defaultAddressSetFingerprint = null
    }

    private fun isNonVpnInternetNetwork(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun isVpnNetwork(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
}
