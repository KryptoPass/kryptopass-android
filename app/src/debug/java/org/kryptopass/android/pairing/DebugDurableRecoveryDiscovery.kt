package org.kryptopass.android.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded NSD start monitor for persistent Desktop recovery services. */
internal class DebugDurableRecoveryDiscovery(
    context: Context,
    private val listener: Listener,
) : AutoCloseable {
    interface Listener {
        fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>)
        fun onDiscoveryError()
        fun onDiscoveryStarted()
        fun onNetworkChanged()
    }

    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closeOnce = AtomicBoolean(false)
    private var discovery: DebugLanDiscovery? = null
    private var startFailures = 0
    private var retryRunnable: Runnable? = null
    private var restartRunnable: Runnable? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkCallbackRegistered = false
    private val networkAddresses = HashMap<Network, Set<String>>()

    fun start() {
        if (closeOnce.get()) return
        mainHandler.post {
            if (closeOnce.get()) return@post
            registerNetworkMonitor()
            startDiscoveryAttempt()
        }
    }

    /** A user action or a network transition begins a fresh, still bounded discovery episode. */
    fun restart() {
        if (closeOnce.get()) return
        mainHandler.post {
            if (closeOnce.get()) return@post
            retryRunnable?.let(mainHandler::removeCallbacks)
            retryRunnable = null
            startFailures = 0
            stopDiscovery()
            startDiscoveryAttempt()
        }
    }

    override fun close() {
        if (!closeOnce.compareAndSet(false, true)) return
        mainHandler.post {
            retryRunnable?.let(mainHandler::removeCallbacks)
            retryRunnable = null
            restartRunnable?.let(mainHandler::removeCallbacks)
            restartRunnable = null
            stopDiscovery()
            val callback = networkCallback
            networkCallback = null
            if (callback != null && networkCallbackRegistered) {
                try {
                    connectivityManager?.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                    // The process may already have released this callback.
                }
            }
            networkCallbackRegistered = false
            synchronized(networkAddresses) { networkAddresses.clear() }
        }
    }

    private fun startDiscoveryAttempt() {
        if (closeOnce.get() || discovery != null) return
        var started = false
        lateinit var current: DebugLanDiscovery
        current = DebugLanDiscovery(
            appContext,
            object : DebugLanDiscovery.Listener {
                override fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
                    if (!closeOnce.get() && discovery === current) listener.onEndpointsChanged(endpoints)
                }

                override fun onDiscoveryStarted() {
                    if (closeOnce.get() || discovery !== current) return
                    started = true
                    startFailures = 0
                    listener.onDiscoveryStarted()
                }

                override fun onError() {
                    if (closeOnce.get() || discovery !== current) return
                    discovery = null
                    current.close()
                    listener.onDiscoveryError()
                    if (!started) scheduleRetry()
                }
            },
            onlyResume = true,
        )
        discovery = current
        current.start()
    }

    private fun scheduleRetry() {
        if (startFailures >= MAX_START_ATTEMPTS) return
        val delay = RETRY_DELAYS_MS[startFailures.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        startFailures++
        lateinit var retry: Runnable
        retry = Runnable {
            if (retryRunnable === retry) {
                retryRunnable = null
                startDiscoveryAttempt()
            }
        }
        retryRunnable = retry
        mainHandler.postDelayed(retry, delay)
    }

    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val manager = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(networkAddresses) { networkAddresses.putIfAbsent(network, emptySet()) }
                requestNetworkRestart()
            }

            override fun onLost(network: Network) {
                val wasTracked = synchronized(networkAddresses) { networkAddresses.remove(network) != null }
                if (wasTracked) requestNetworkRestart()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
                val addresses = linkProperties.linkAddresses.asSequence()
                    .map { it.address.hostAddress.orEmpty() }
                    .filter(DebugLanAddress::isAllowed)
                    .toSet()
                val changed = synchronized(networkAddresses) {
                    val previous = networkAddresses[network] ?: return@synchronized false
                    if (previous == addresses) false else {
                        networkAddresses[network] = addresses
                        true
                    }
                }
                if (changed) requestNetworkRestart()
            }
        }
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            manager.registerNetworkCallback(request, callback)
            networkCallback = callback
            networkCallbackRegistered = true
        } catch (_: Exception) {
            // NSD remains active; callers can explicitly restart after permission/network changes.
        }
    }

    private fun requestNetworkRestart() {
        if (closeOnce.get()) return
        mainHandler.post {
            if (closeOnce.get()) return@post
            restartRunnable?.let(mainHandler::removeCallbacks)
            val restart = Runnable {
                restartRunnable = null
                if (closeOnce.get()) return@Runnable
                listener.onNetworkChanged()
                restart()
            }
            restartRunnable = restart
            mainHandler.postDelayed(restart, NETWORK_RESTART_DEBOUNCE_MS)
        }
    }

    private fun stopDiscovery() {
        val old = discovery
        discovery = null
        old?.close()
    }

    private companion object {
        const val MAX_START_ATTEMPTS = 3
        const val NETWORK_RESTART_DEBOUNCE_MS = 1_000L
        val RETRY_DELAYS_MS = longArrayOf(2_000L, 5_000L, 15_000L)
    }
}
