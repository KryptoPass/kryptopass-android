package org.kryptopass.connection

import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.core.ffi.RouteKind
import org.kryptopass.net.NetworkEyes
import org.kryptopass.net.NetworkGate
import org.kryptopass.net.NetworkLook
import org.kryptopass.net.NetworkNotices
import org.kryptopass.net.NetworkRules
import org.kryptopass.net.NetworkState
import org.kryptopass.net.WayOut
import org.kryptopass.net.readingOf

/** Listens to the notices of the network and tells, on the main thread, each time what is allowed is another thing. */
internal class NetworkWatch(
    rules: () -> NetworkRules?,
    eyes: NetworkEyes,
    private val notices: NetworkNotices,
    private val onChanged: (NetworkState<NetworkLook>) -> Unit,
) : AutoCloseable {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val interfaces = MutableStateFlow(emptyList<String>())
    /** The newest state that was told, or is about to be. */
    private var latest: NetworkState<NetworkLook>? = null

    /** What the passes ask. */
    val gate = NetworkGate(rules) { readingOf(eyes.look().also { interfaces.value = lanInterfacesOf(it) }) }

    /** The Wi-Fi and Ethernet interfaces of the last look, by the name the system gives them. */
    val lanInterfaces: StateFlow<List<String>> = interfaces.asStateFlow()

    /** Looks again at every notice of the network, until cancelled. */
    suspend fun watch() {
        notices.notices().collect { now() }
    }

    /** What is allowed now. */
    fun now(): NetworkState<NetworkLook> = gate.now().also(::publish)

    private fun publish(state: NetworkState<NetworkLook>) {
        if (closed.get()) return
        synchronized(lock) {
            if (state.edition <= (latest?.edition ?: 0L)) return
            latest = state
            val kind = (state.way?.wayOut as? WayOut.By)?.network?.kind
            android.util.Log.i("KryptoPassRecovery", "phase=network_generation generation=${state.edition} " +
                "route=$kind vpn=${kind?.let { it == RouteKind.VPN }} ${state.describeRule()} " +
                "vpn_only=${state.rules?.vpnOnly} lan_with_vpn=${state.rules?.lanWithVpn}")
        }
        val notify = Runnable { if (!closed.get()) synchronized(lock) { latest }?.let(onChanged) }
        if (Looper.myLooper() == Looper.getMainLooper()) notify.run() else mainHandler.post(notify)
    }

    private fun lanInterfacesOf(look: NetworkLook): List<String> = look.networks.orEmpty()
        .filter { it.kind == RouteKind.WIFI || it.kind == RouteKind.ETHERNET }
        .mapNotNull { it.link?.interfaceName }.distinct().sorted()

    /** Nothing more is told. The listeners go when [watch] is cancelled. */
    override fun close() {
        closed.set(true)
    }
}
