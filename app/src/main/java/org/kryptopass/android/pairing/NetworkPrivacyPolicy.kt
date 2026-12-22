package org.kryptopass.android.pairing

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import org.kryptopass.android.ui.DeviceNetworkBlockReason
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import org.kryptopass.android.ui.DeviceNetworkPrivacyState
import org.kryptopass.android.ui.DeviceNetworkRoute
import java.util.concurrent.atomic.AtomicBoolean
import org.kryptopass.core.ffi.BlockReason
import org.kryptopass.core.ffi.NetworkFacts
import org.kryptopass.core.ffi.decideRoutes
import org.kryptopass.core.ffi.NetworkSettings as FfiNetworkSettings
import org.kryptopass.core.ffi.RouteKind as FfiRouteKind

/** Stable, address-free input for the pure policy resolver. */
internal data class EffectiveNetworkSnapshot(
    val defaultPresent: Boolean,
    val hasInternet: Boolean,
    val route: NetworkRouteKind,
    val isVpn: Boolean,
    val sameRouteInternetNetworks: Int,
    val unknownInternetNetworkPresent: Boolean,
    val inventoryKnown: Boolean,
    val linkPropertiesKnown: Boolean = true,
)

internal enum class NetworkRouteKind {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    OTHER,
    UNKNOWN,
}

internal sealed interface NetworkPrivacyDecision {
    data class Allowed(val networkIgnoreMask: Int) : NetworkPrivacyDecision
    data class Blocked(val reason: DeviceNetworkBlockReason) : NetworkPrivacyDecision
}

/** Applies the network rule from the core (`kp-net`) to Android's network facts. */
internal object NetworkPrivacyResolver {
    /** The Internet decision, with the WebRTC adapter mask for the one route it may use. */
    fun resolve(
        settings: DeviceNetworkPrivacySettings,
        snapshot: EffectiveNetworkSnapshot,
    ): NetworkPrivacyDecision {
        val decision = decide(settings, snapshot)
        decision.internetBlocked?.let { return NetworkPrivacyDecision.Blocked(it.toUi()) }
        val route = when (decision.internetRoute) {
            FfiRouteKind.WIFI -> NetworkRouteKind.WIFI
            FfiRouteKind.CELLULAR -> NetworkRouteKind.CELLULAR
            FfiRouteKind.ETHERNET -> NetworkRouteKind.ETHERNET
            FfiRouteKind.VPN -> NetworkRouteKind.VPN
            FfiRouteKind.OTHER, null -> return NetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.AMBIGUOUS_ROUTE)
        }
        return NetworkPrivacyDecision.Allowed(networkIgnoreMaskFor(route))
    }

    /** Whether the local network may be used now. */
    fun lanAllowed(settings: DeviceNetworkPrivacySettings, snapshot: EffectiveNetworkSnapshot): Boolean =
        !settings.relayOnly && decide(settings, snapshot).lanBlocked == null

    private fun decide(settings: DeviceNetworkPrivacySettings, snapshot: EffectiveNetworkSnapshot) =
        decideRoutes(
            FfiNetworkSettings(vpnOnly = settings.vpnOnly, lanWithVpn = settings.lanWithVpn),
            NetworkFacts(
                route = if (!snapshot.defaultPresent) null else when (snapshot.route) {
                    NetworkRouteKind.WIFI -> FfiRouteKind.WIFI
                    NetworkRouteKind.CELLULAR -> FfiRouteKind.CELLULAR
                    NetworkRouteKind.ETHERNET -> FfiRouteKind.ETHERNET
                    NetworkRouteKind.VPN -> FfiRouteKind.VPN
                    NetworkRouteKind.NONE, NetworkRouteKind.OTHER, NetworkRouteKind.UNKNOWN -> FfiRouteKind.OTHER
                },
                hasInternet = snapshot.hasInternet,
                vpn = snapshot.isVpn,
                sameKindNetworks = snapshot.sameRouteInternetNetworks.coerceAtLeast(0).toUInt(),
                unknownNetworkPresent = snapshot.unknownInternetNetworkPresent,
                inventoryKnown = snapshot.inventoryKnown,
                addressesKnown = snapshot.linkPropertiesKnown,
            ),
        )

    private fun BlockReason.toUi(): DeviceNetworkBlockReason = when (this) {
        BlockReason.VPN_REQUIRED -> DeviceNetworkBlockReason.VPN_REQUIRED
        BlockReason.VPN_UNVERIFIABLE -> DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE
        BlockReason.NO_ROUTE -> DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE
        BlockReason.NO_INTERNET -> DeviceNetworkBlockReason.INTERNET_UNAVAILABLE
        BlockReason.INVENTORY_UNAVAILABLE -> DeviceNetworkBlockReason.NETWORK_INVENTORY_UNAVAILABLE
        BlockReason.AMBIGUOUS_ROUTE, BlockReason.LAN_OFF_WITH_VPN -> DeviceNetworkBlockReason.AMBIGUOUS_ROUTE
    }

    internal fun networkIgnoreMaskFor(route: NetworkRouteKind): Int {
        val selected = when (route) {
            NetworkRouteKind.WIFI -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_WIFI
            NetworkRouteKind.CELLULAR -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or CELLULAR_SUBTYPES
            NetworkRouteKind.ETHERNET -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_ETHERNET
            NetworkRouteKind.VPN -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_VPN
            else -> return ALL_KNOWN_ADAPTER_TYPES
        }
        return ALL_KNOWN_ADAPTER_TYPES and selected.inv()
    }

    private val SUPPORTED_PHYSICAL_ROUTES = setOf(
        NetworkRouteKind.WIFI,
        NetworkRouteKind.CELLULAR,
        NetworkRouteKind.ETHERNET,
    )
    private val ALL_KNOWN_ADAPTER_TYPES =
        org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_ETHERNET or
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_WIFI or
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK or
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_ANY or CELLULAR_SUBTYPES

    // The M150 native AdapterType enum has these bits, although its Java Options wrapper omits them.
    private const val CELLULAR_SUBTYPES = (1 shl 6) or (1 shl 7) or (1 shl 8) or (1 shl 9)
}

/** Synchronous commit ensures settings are durable before a later network operation can begin. */
internal class NetworkPrivacySettingsStore(context: Context) {
    private val preferences: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Volatile
    var healthy: Boolean = true
        private set

    @Synchronized
    fun readSettings(): DeviceNetworkPrivacySettings {
        return try {
            val defaults = DeviceNetworkPrivacySettings()
            // Relay-only is a debug tool; a release build never inherits it.
            val relayOnly = org.kryptopass.android.BuildConfig.DEBUG && preferences.getBoolean(KEY_RELAY_ONLY, false)
            val settings = DeviceNetworkPrivacySettings(
                vpnOnly = preferences.getBoolean(KEY_VPN_ONLY, defaults.vpnOnly),
                lanWithVpn = preferences.getBoolean(KEY_LAN_WITH_VPN, defaults.lanWithVpn),
                relayOnly = relayOnly,
            )
            healthy = true
            settings
        } catch (_: Exception) {
            healthy = false
            // Corruption is fail-closed; do not silently turn a previously strict preference into
            // unrestricted Internet access.
            DeviceNetworkPrivacySettings(vpnOnly = true)
        }
    }

    @Synchronized
    fun saveSettings(settings: DeviceNetworkPrivacySettings): Boolean {
        val saved = try {
            preferences.edit()
                .putBoolean(KEY_VPN_ONLY, settings.vpnOnly)
                .putBoolean(KEY_LAN_WITH_VPN, settings.lanWithVpn)
                .putBoolean(KEY_RELAY_ONLY, settings.relayOnly)
                .commit()
        } catch (_: Exception) {
            false
        }
        healthy = saved
        return saved
    }

    private companion object {
        const val PREFERENCES = "kp_network_settings_v1"
        const val KEY_VPN_ONLY = "vpn_only"
        const val KEY_LAN_WITH_VPN = "lan_with_vpn"
        const val KEY_RELAY_ONLY = "relay_only"
    }
}

internal data class NetworkSample(
    val snapshot: EffectiveNetworkSnapshot,
    val network: Network?,
    val linkPropertiesFingerprint: String? = null,
    val inventoryFingerprint: String? = null,
)

/** Canonical, non-sensitive input used only to detect route-affecting network changes. */
internal data class LinkPropertiesFingerprintInput(
    val interfaceName: String?,
    val addresses: List<String>,
    val routes: List<String>,
    val dnsServers: List<String>,
    val domains: String?,
    val privateDnsActive: Boolean,
    val privateDnsServerName: String?,
    val stackedLinks: List<LinkPropertiesFingerprintInput>,
) {
    override fun toString(): String = "LinkPropertiesFingerprintInput([redacted])"
}

internal data class NetworkFingerprintEntry(
    val networkHandle: Long,
    val route: NetworkRouteKind,
    val hasInternet: Boolean,
    val linkProperties: LinkPropertiesFingerprintInput?,
) {
    override fun toString(): String = "NetworkFingerprintEntry([redacted])"
}

/**
 * Stable change detector. It excludes transient signal strength, bandwidth and validated state;
 * address, prefix, route, DNS, effective-default and VPN/transport changes remain significant.
 */
internal object NetworkInventoryFingerprint {
    fun compute(defaultNetworkHandle: Long?, entries: List<NetworkFingerprintEntry>): String =
        digest { output ->
            put(output, "inventory-v1")
            put(output, defaultNetworkHandle?.toString())
            val ordered = entries.sortedBy { it.networkHandle }
            put(output, ordered.size.toString())
            ordered.forEach { entry ->
                put(output, entry.networkHandle.toString())
                put(output, entry.route.name)
                put(output, entry.hasInternet.toString())
                putLink(output, entry.linkProperties, 0)
            }
        }

    fun fingerprintLink(properties: LinkPropertiesFingerprintInput): String =
        digest { output -> putLink(output, properties, 0) }

    private fun putLink(
        output: java.security.MessageDigest,
        properties: LinkPropertiesFingerprintInput?,
        depth: Int,
    ) {
        if (properties == null) {
            put(output, null)
            return
        }
        put(output, "link")
        put(output, properties.interfaceName)
        put(output, properties.domains)
        put(output, properties.privateDnsActive.toString())
        put(output, properties.privateDnsServerName)
        putList(output, properties.addresses)
        putList(output, properties.routes)
        putList(output, properties.dnsServers)
        if (depth >= MAX_STACK_DEPTH) {
            put(output, "stack-depth-limit")
            return
        }
        val orderedStacks = properties.stackedLinks.sortedBy { fingerprintLink(it) }
        put(output, orderedStacks.size.toString())
        orderedStacks.forEach { putLink(output, it, depth + 1) }
    }

    private fun putList(output: java.security.MessageDigest, values: List<String>) {
        val ordered = values.sorted()
        put(output, ordered.size.toString())
        ordered.forEach { put(output, it) }
    }

    private fun put(output: java.security.MessageDigest, value: String?) {
        if (value == null) {
            output.update(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte()))
            return
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        try {
            val length = bytes.size
            output.update((length ushr 24).toByte())
            output.update((length ushr 16).toByte())
            output.update((length ushr 8).toByte())
            output.update(length.toByte())
            output.update(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private inline fun digest(update: (java.security.MessageDigest) -> Unit): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        update(digest)
        val bytes = digest.digest()
        return try { bytes.joinToString("") { "%02x".format(it) } } finally { bytes.fill(0) }
    }

    private const val MAX_STACK_DEPTH = 8
}

internal fun interface NetworkSnapshotProvider {
    fun read(): NetworkSample
}

internal data class InternetNetworkCapture(
    val generation: Long,
    val network: Network,
    val networkIgnoreMask: Int,
    val relayOnly: Boolean,
    /** With a VPN, the addresses of its interface: every local ICE candidate must use one. */
    val vpnAddresses: Set<java.net.InetAddress>? = null,
) {
    override fun toString(): String = "InternetNetworkCapture([redacted])"
}

/** Generation lease for a LAN operation. The exception bit is true only for explicit local policy. */
internal data class LanNetworkCapture(
    val generation: Long,
    val network: Network,
    val networkIgnoreMask: Int,
    val allowPhysicalNetworkException: Boolean,
    val targetHost: String? = null,
    /**
     * With a VPN that leaves this LAN destination out of its routes: open sockets on the VPN
     * network and let the system send them over the LAN. A non-bypassable VPN (Proton, for
     * example) forbids binding to the Wi-Fi network itself (EPERM).
     */
    val socketNetwork: Network? = null,
) {
    override fun toString(): String = "LanNetworkCapture([redacted])"
}

/** Process-owned policy, effective-default observer, persisted controls and generation counter. */
internal class NetworkPrivacyController(
    context: Context,
    private val onChanged: (DeviceNetworkPrivacyState) -> Unit,
    private val snapshotProvider: NetworkSnapshotProvider = AndroidDebugNetworkSnapshotProvider(context),
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val settingsStore = NetworkPrivacySettingsStore(appContext)
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null
    private var internetCallback: ConnectivityManager.NetworkCallback? = null
    private var settings = settingsStore.readSettings()
    private var sample = snapshotProvider.read()
    private var generation = 1L
    private var state = makeStateLocked()
    private var lastPublishedSettings = settings

    fun start() {
        synchronized(lock) {
            if (closed.get() || defaultCallback != null) return
            val default = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
                override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = refresh()
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = refresh()
            }
            val internet = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
                override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = refresh()
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = refresh()
            }
            try {
                connectivity?.registerDefaultNetworkCallback(default, mainHandler)
                defaultCallback = default
                connectivity?.registerNetworkCallback(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                    internet,
                    mainHandler,
                )
                internetCallback = internet
            } catch (_: Exception) {
                runCatching { connectivity?.unregisterNetworkCallback(default) }
                runCatching { connectivity?.unregisterNetworkCallback(internet) }
                defaultCallback = null
                internetCallback = null
            }
        }
        refresh(forcePublish = true)
    }

    fun currentState(): DeviceNetworkPrivacyState {
        refresh()
        return synchronized(lock) { state }
    }

    fun updateSettings(value: DeviceNetworkPrivacySettings): Boolean {
        if (closed.get()) return false
        if (!settingsStore.saveSettings(value)) {
            refresh()
            return false
        }
        synchronized(lock) { settings = value }
        refresh()
        return true
    }

    fun isLanAllowed(): Boolean {
        refresh()
        return synchronized(lock) { state.lanAllowed }
    }

    fun captureLan(host: String? = null): LanNetworkCapture? {
        refresh()
        if (host != null && !LanAddress.isAllowed(host)) return null
        return synchronized(lock) {
            if (!settingsStore.healthy || !state.lanAllowed) return@synchronized null
            val vpnRoute = sample.snapshot.isVpn || sample.snapshot.route == NetworkRouteKind.VPN
            val lane = if (vpnRoute) resolveExplicitLanNetwork(host) else {
                val defaultNetwork = sample.network ?: return@synchronized null
                resolveLanRouteForNetwork(defaultNetwork, host, sample.snapshot.route)
            } ?: return@synchronized null
            val socketNetwork = if (vpnRoute && host != null) vpnExcludedLanNetwork(host) else null
            LanNetworkCapture(
                generation = generation,
                network = lane.network,
                networkIgnoreMask = NetworkPrivacyResolver.networkIgnoreMaskFor(lane.routeKind),
                allowPhysicalNetworkException = vpnRoute,
                targetHost = host,
                socketNetwork = socketNetwork,
            )
        }
    }

    fun isLanCurrent(capture: LanNetworkCapture): Boolean {
        refresh()
        return synchronized(lock) {
            val vpnRoute = sample.snapshot.isVpn || sample.snapshot.route == NetworkRouteKind.VPN
            generation == capture.generation && state.lanAllowed &&
                (if (vpnRoute) capture.allowPhysicalNetworkException
                else sample.network == capture.network)
        }
    }

    fun isCurrentLan(capture: LanNetworkCapture): Boolean = isLanCurrent(capture)

    /** The VPN network, when none of its routes covers [host]: LAN traffic then skips the tunnel. */
    private fun vpnExcludedLanNetwork(host: String): Network? {
        val vpnNetwork = sample.network ?: return null
        val destination = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return null
        val routes = runCatching { connectivity?.getLinkProperties(vpnNetwork) }.getOrNull()?.routes ?: return null
        val tunnelled = routes.any { route ->
            runCatching { route.destination.prefixLength > 0 && route.destination.contains(destination) }.getOrDefault(false)
        } || routes.any { it.isDefaultRoute }
        android.util.Log.i("KryptoPassRecovery", "phase=lan_capture vpn_routes_cover_lan=$tunnelled")
        return if (tunnelled) null else vpnNetwork
    }

    private fun resolveExplicitLanNetwork(host: String?): LanRoute? {
        val manager = connectivity ?: return null
        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull() ?: return null
        val destination = host?.let { runCatching { java.net.InetAddress.getByName(it) }.getOrNull() }
        if (host != null && destination == null) return null
        var selected: LanRoute? = null
        val physicalCounts = mutableMapOf<NetworkRouteKind, Int>()
        for (network in networks) {
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return null
            val kind = routeKind(caps)
            if (kind == NetworkRouteKind.UNKNOWN || kind == NetworkRouteKind.OTHER) return null
            if (kind !in setOf(NetworkRouteKind.WIFI, NetworkRouteKind.ETHERNET)) continue
            physicalCounts[kind] = (physicalCounts[kind] ?: 0) + 1
            val properties = runCatching { manager.getLinkProperties(network) }.getOrNull() ?: return null
            val matching = destination == null || LanRouteReachability.matches(
                properties.routes.map { it.destination }, destination,
            )
            if (matching) {
                if (selected != null) return null
                selected = LanRoute(network, kind)
            }
        }
        val chosen = selected ?: return null
        // Native networkIgnoreMask cannot distinguish two interfaces of the same adapter type.
        if (physicalCounts[chosen.routeKind] != 1) return null
        return chosen
    }

    private fun resolveLanRouteForNetwork(
        network: Network,
        host: String?,
        selectedRouteKind: NetworkRouteKind,
    ): LanRoute? {
        if (selectedRouteKind !in setOf(NetworkRouteKind.WIFI, NetworkRouteKind.ETHERNET)) return null
        val manager = connectivity ?: return null
        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull() ?: return null
        var sameTypeCount = 0
        for (candidate in networks) {
            val caps = runCatching { manager.getNetworkCapabilities(candidate) }.getOrNull() ?: return null
            val kind = routeKind(caps)
            if (kind == NetworkRouteKind.UNKNOWN || kind == NetworkRouteKind.OTHER) return null
            if (kind == selectedRouteKind) sameTypeCount++
        }
        if (sameTypeCount != 1) {
            android.util.Log.i("KryptoPassRecovery", "phase=lan_capture reason=ambiguous_route count=$sameTypeCount")
            return null
        }
        val properties = runCatching { manager.getLinkProperties(network) }.getOrNull() ?: return null
        if (host != null) {
            val destination = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return null
            if (!LanRouteReachability.matches(properties.routes.map { it.destination }, destination)) {
                android.util.Log.i("KryptoPassRecovery", "phase=lan_capture reason=no_route_to_host")
                return null
            }
        }
        return LanRoute(network, selectedRouteKind)
    }

    private data class LanRoute(val network: Network, val routeKind: NetworkRouteKind)

    private fun routeKind(capabilities: NetworkCapabilities): NetworkRouteKind = routeKindFor(capabilities)

    /** Must be called before credentials, DNS, broker, signaling, STUN/TURN, or ICE gathering. */
    fun captureInternet(): InternetNetworkCapture? {
        refresh()
        return synchronized(lock) {
            if (!settingsStore.healthy) return@synchronized null
            val decision = NetworkPrivacyResolver.resolve(settings, sample.snapshot)
            val allowed = decision as? NetworkPrivacyDecision.Allowed ?: return@synchronized null
            val network = sample.network ?: return@synchronized null
            if (!state.internetAllowed) return@synchronized null
            val vpnAddresses = if (sample.snapshot.isVpn || sample.snapshot.route == NetworkRouteKind.VPN) {
                val addresses = runCatching { connectivity?.getLinkProperties(network) }.getOrNull()
                    ?.linkAddresses?.map { it.address }?.toSet()
                if (addresses.isNullOrEmpty()) {
                    android.util.Log.i("KryptoPassRecovery", "phase=internet_capture reason=vpn_addresses_unavailable")
                    return@synchronized null
                }
                addresses
            } else null
            InternetNetworkCapture(generation, network, allowed.networkIgnoreMask, settings.relayOnly, vpnAddresses)
        }
    }

    fun isCurrent(capture: InternetNetworkCapture): Boolean {
        refresh()
        return synchronized(lock) {
            generation == capture.generation && sample.network == capture.network &&
                state.internetAllowed && state.settings.relayOnly == capture.relayOnly
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val callbacks = synchronized(lock) {
            val result = listOfNotNull(defaultCallback, internetCallback)
            defaultCallback = null
            internetCallback = null
            result
        }
        callbacks.forEach { callback -> runCatching { connectivity?.unregisterNetworkCallback(callback) } }
    }

    private fun refresh(forcePublish: Boolean = false) {
        if (closed.get()) return
        val nextSample = runCatching(snapshotProvider::read).getOrElse {
            NetworkSample(
                EffectiveNetworkSnapshot(false, false, NetworkRouteKind.UNKNOWN, false, 0, true, false, false),
                null,
            )
        }
        val nextState: DeviceNetworkPrivacyState
        val changed: Boolean
        synchronized(lock) {
            val nextDecision = if (!settingsStore.healthy) {
                NetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE)
            } else NetworkPrivacyResolver.resolve(settings, nextSample.snapshot)
            // Only the effective default route invalidates captures. Inventory churn on other
            // networks (background mobile data, IPv6 temporary addresses elsewhere) is already
            // summarized by the snapshot counters and must not cancel pairing or sessions.
            val changes = buildList {
                if (nextSample.snapshot != sample.snapshot) add("snapshot")
                if (nextSample.network != sample.network) add("network")
                if (nextSample.linkPropertiesFingerprint != sample.linkPropertiesFingerprint) add("link")
                if (settingsStore.healthy != previousStoreHealth) add("store")
                if (nextDecision != lastDecision) add("decision")
                if (settings != lastPublishedSettings) add("settings")
            }
            changed = changes.isNotEmpty()
            if (!changed && !forcePublish) {
                sample = nextSample
                return
            }
            sample = nextSample
            previousStoreHealth = settingsStore.healthy
            lastPublishedSettings = settings
            lastDecision = nextDecision
            if (changed) {
                generation = if (generation == Long.MAX_VALUE) 1L else generation + 1L
                android.util.Log.i("KryptoPassRecovery", "phase=network_generation changed=${changes.joinToString("|")} " +
                    "route=${nextSample.snapshot.route} vpn=${nextSample.snapshot.isVpn} decision=$nextDecision " +
                    "vpn_only=${settings.vpnOnly} lan_with_vpn=${settings.lanWithVpn}")
            }
            state = makeStateLocked()
            nextState = state
        }
        if (!closed.get()) {
            val notify = Runnable { if (!closed.get()) onChanged(nextState) }
            if (Looper.myLooper() == Looper.getMainLooper()) notify.run() else mainHandler.post(notify)
        }
    }

    private var previousStoreHealth = settingsStore.healthy
    private var lastDecision: NetworkPrivacyDecision? = null

    private fun makeStateLocked(): DeviceNetworkPrivacyState {
        val snap = sample.snapshot
        val decision = if (!settingsStore.healthy) {
            NetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE)
        } else {
            NetworkPrivacyResolver.resolve(settings, snap)
        }
        val reason = (decision as? NetworkPrivacyDecision.Blocked)?.reason ?: DeviceNetworkBlockReason.NONE
        return DeviceNetworkPrivacyState(
            settings = settings,
            route = snap.route.toUiRoute(),
            vpnDetected = snap.isVpn,
            lanAllowed = settingsStore.healthy && NetworkPrivacyResolver.lanAllowed(settings, snap),
            internetAllowed = decision is NetworkPrivacyDecision.Allowed,
            blockReason = reason,
            generation = generation,
        )
    }

    private fun NetworkRouteKind.toUiRoute(): DeviceNetworkRoute = when (this) {
        NetworkRouteKind.NONE -> DeviceNetworkRoute.NONE
        NetworkRouteKind.WIFI -> DeviceNetworkRoute.WIFI
        NetworkRouteKind.CELLULAR -> DeviceNetworkRoute.MOBILE
        NetworkRouteKind.ETHERNET -> DeviceNetworkRoute.ETHERNET
        NetworkRouteKind.VPN -> DeviceNetworkRoute.VPN
        NetworkRouteKind.OTHER -> DeviceNetworkRoute.OTHER
        NetworkRouteKind.UNKNOWN -> DeviceNetworkRoute.UNKNOWN
    }
}

private class AndroidDebugNetworkSnapshotProvider(context: Context) : NetworkSnapshotProvider {
    private val connectivity = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override fun read(): NetworkSample {
        val manager = connectivity ?: return NetworkSample(
            EffectiveNetworkSnapshot(false, false, NetworkRouteKind.UNKNOWN, false, 0, true, false), null,
        )
        val default = runCatching { manager.activeNetwork }.getOrNull()
        val defaultCaps = default?.let { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
        val route = defaultCaps?.let(::routeKind) ?: if (default == null) NetworkRouteKind.NONE else NetworkRouteKind.UNKNOWN
        val hasInternet = defaultCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isVpn = defaultCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val linkProperties = default?.let { runCatching { manager.getLinkProperties(it) }.getOrNull() }
        val linkPropertiesInput = linkProperties?.let(::linkPropertiesFingerprintInput)
        val linkFingerprint = linkPropertiesInput?.let(NetworkInventoryFingerprint::fingerprintLink)

        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull()
        if (networks == null) {
            return NetworkSample(
                EffectiveNetworkSnapshot(default != null, hasInternet, route, isVpn, 0, true, false, false),
                default,
                linkFingerprint,
            )
        }
        // Count every matching native adapter, including networks without Internet capability:
        // they can still produce host candidates or probes in WebRTC.
        var sameRouteCount = 0
        var unknownInternet = false
        var inventoryKnown = true
        var linkPropertiesKnown = true
        val fingerprintEntries = ArrayList<NetworkFingerprintEntry>(networks.size)
        networks.forEach { network ->
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
            if (caps == null) {
                inventoryKnown = false
                fingerprintEntries += NetworkFingerprintEntry(
                    network.networkHandle,
                    NetworkRouteKind.UNKNOWN,
                    hasInternet = false,
                    linkProperties = null,
                )
                return@forEach
            }
            val properties = runCatching { manager.getLinkProperties(network) }.getOrNull()
            if (properties == null) linkPropertiesKnown = false
            val kind = routeKind(caps)
            val networkHasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            fingerprintEntries += NetworkFingerprintEntry(
                networkHandle = network.networkHandle,
                route = kind,
                hasInternet = networkHasInternet,
                linkProperties = properties?.let(::linkPropertiesFingerprintInput),
            )
            if (kind == NetworkRouteKind.UNKNOWN || kind == NetworkRouteKind.OTHER) unknownInternet = true
            if (kind == route) sameRouteCount += 1
        }
        val inventoryFingerprint = NetworkInventoryFingerprint.compute(
            defaultNetworkHandle = default?.networkHandle,
            entries = fingerprintEntries,
        )
        return NetworkSample(
            EffectiveNetworkSnapshot(
                defaultPresent = default != null,
                hasInternet = hasInternet,
                route = route,
                isVpn = isVpn,
                sameRouteInternetNetworks = sameRouteCount,
                unknownInternetNetworkPresent = unknownInternet,
                inventoryKnown = inventoryKnown,
                linkPropertiesKnown = linkPropertiesKnown && (default == null || linkProperties != null),
            ),
            default,
            linkFingerprint,
            inventoryFingerprint,
        )
    }

    private fun routeKind(capabilities: NetworkCapabilities): NetworkRouteKind = routeKindFor(capabilities)

    private fun linkPropertiesFingerprintInput(
        properties: android.net.LinkProperties,
    ): LinkPropertiesFingerprintInput {
        val addresses = properties.linkAddresses.map { address ->
            "${address.address.hostAddress}/${address.prefixLength}"
        }.sorted()
        val routes = properties.routes.map { route ->
            val destination = route.destination
            val destinationAddress = destination?.address?.hostAddress.orEmpty()
            val destinationPrefix = destination?.prefixLength?.toString().orEmpty()
            val gateway = route.gateway?.hostAddress.orEmpty()
            val routeInterface = route.`interface`.orEmpty()
            "$destinationAddress/$destinationPrefix|$gateway|$routeInterface|${route.isDefaultRoute}"
        }.sorted()
        val dnsServers = properties.dnsServers.mapNotNull { it.hostAddress }.sorted()
        val privateDnsActive = properties.isPrivateDnsActive
        val privateDnsServerName = properties.privateDnsServerName
        return LinkPropertiesFingerprintInput(
            interfaceName = properties.interfaceName,
            addresses = addresses,
            routes = routes,
            dnsServers = dnsServers,
            domains = properties.domains,
            privateDnsActive = privateDnsActive,
            privateDnsServerName = privateDnsServerName,
            // This compile SDK does not expose stacked LinkProperties. The public default
            // LinkProperties routes, addresses and DNS above remain the canonical inputs.
            stackedLinks = emptyList(),
        )
    }
}

private fun routeKindFor(capabilities: NetworkCapabilities): NetworkRouteKind {
    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return NetworkRouteKind.VPN
    val physical = buildList {
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(NetworkRouteKind.WIFI)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(NetworkRouteKind.CELLULAR)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(NetworkRouteKind.ETHERNET)
    }
    if (physical.size == 1) return physical.single()
    if (physical.size > 1) return NetworkRouteKind.UNKNOWN
    return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)
    ) NetworkRouteKind.OTHER else NetworkRouteKind.UNKNOWN
}
