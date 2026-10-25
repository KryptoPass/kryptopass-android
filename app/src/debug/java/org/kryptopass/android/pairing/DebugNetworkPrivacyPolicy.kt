package org.kryptopass.android.pairing

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.kryptopass.android.ui.DeviceNetworkBlockReason
import org.kryptopass.android.ui.DeviceNetworkPrivacyMode
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import org.kryptopass.android.ui.DeviceNetworkPrivacyState
import org.kryptopass.android.ui.DeviceNetworkRoute
import java.util.concurrent.atomic.AtomicBoolean

/** Stable, address-free input for the pure policy resolver. */
internal data class DebugEffectiveNetworkSnapshot(
    val defaultPresent: Boolean,
    val hasInternet: Boolean,
    val route: DebugNetworkRouteKind,
    val isVpn: Boolean,
    val sameRouteInternetNetworks: Int,
    val unknownInternetNetworkPresent: Boolean,
    val inventoryKnown: Boolean,
    val linkPropertiesKnown: Boolean = true,
)

internal enum class DebugNetworkRouteKind {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    OTHER,
    UNKNOWN,
}

internal sealed interface DebugNetworkPrivacyDecision {
    data class Allowed(val networkIgnoreMask: Int) : DebugNetworkPrivacyDecision
    data class Blocked(val reason: DeviceNetworkBlockReason) : DebugNetworkPrivacyDecision
}

/** Pure resolver seam: it can be exercised with fake capabilities without Android networking. */
internal object DebugNetworkPrivacyResolver {
    fun resolve(
        settings: DeviceNetworkPrivacySettings,
        snapshot: DebugEffectiveNetworkSnapshot,
    ): DebugNetworkPrivacyDecision {
        if (settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN) {
            return if (!snapshot.defaultPresent || !snapshot.hasInternet || !snapshot.isVpn) {
                DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_REQUIRED)
            } else {
                // NetworkCapabilities proves only the app's effective default network. It does
                // not prove that every native ICE socket, probe, DNS query, and SDP candidate is
                // confined to that VPN, so strict mode remains unavailable on this SDK path.
                DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE)
            }
        }
        if (!snapshot.defaultPresent) {
            return DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE)
        }
        if (!snapshot.hasInternet) {
            return DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.INTERNET_UNAVAILABLE)
        }
        if (snapshot.isVpn || snapshot.route == DebugNetworkRouteKind.VPN) {
            return DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE)
        }
        if (!snapshot.inventoryKnown) {
            return DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.NETWORK_INVENTORY_UNAVAILABLE)
        }
        if (snapshot.route !in SUPPORTED_PHYSICAL_ROUTES || snapshot.sameRouteInternetNetworks != 1 ||
            snapshot.unknownInternetNetworkPresent || !snapshot.linkPropertiesKnown
        ) {
            return DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.AMBIGUOUS_ROUTE)
        }
        return DebugNetworkPrivacyDecision.Allowed(networkIgnoreMaskFor(snapshot.route))
    }

    internal fun networkIgnoreMaskFor(route: DebugNetworkRouteKind): Int {
        val selected = when (route) {
            DebugNetworkRouteKind.WIFI -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_WIFI
            DebugNetworkRouteKind.CELLULAR -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or CELLULAR_SUBTYPES
            DebugNetworkRouteKind.ETHERNET -> org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_ETHERNET
            else -> return ALL_KNOWN_ADAPTER_TYPES
        }
        return ALL_KNOWN_ADAPTER_TYPES and selected.inv()
    }

    private val SUPPORTED_PHYSICAL_ROUTES = setOf(
        DebugNetworkRouteKind.WIFI,
        DebugNetworkRouteKind.CELLULAR,
        DebugNetworkRouteKind.ETHERNET,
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
internal class DebugNetworkPrivacySettingsStore(context: Context) {
    private val preferences: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Volatile
    var healthy: Boolean = true
        private set

    @Synchronized
    fun readSettings(): DeviceNetworkPrivacySettings {
        return try {
            val modeName = preferences.getString(KEY_MODE, null)
            val mode = when (modeName) {
                null -> DeviceNetworkPrivacyMode.FOLLOW_SYSTEM
                "FOLLOW_SYSTEM" -> DeviceNetworkPrivacyMode.FOLLOW_SYSTEM
                "REQUIRE_VPN" -> DeviceNetworkPrivacyMode.REQUIRE_VPN
                else -> {
                    healthy = false
                    return DeviceNetworkPrivacySettings(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN)
                }
            }
            val lan = preferences.getBoolean(KEY_ALLOW_LAN, false)
            val relayOnly = preferences.getBoolean(KEY_RELAY_ONLY, false)
            healthy = true
            DeviceNetworkPrivacySettings(mode, lan, relayOnly)
        } catch (_: Exception) {
            healthy = false
            // Corruption is fail-closed; do not silently turn a previously strict preference into
            // unrestricted Internet access.
            DeviceNetworkPrivacySettings(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN)
        }
    }

    @Synchronized
    fun saveSettings(settings: DeviceNetworkPrivacySettings): Boolean {
        val saved = try {
            preferences.edit()
                .putString(KEY_MODE, settings.mode.name)
                .putBoolean(KEY_ALLOW_LAN, settings.allowLanWhenVpnRequired)
                .putBoolean(KEY_RELAY_ONLY, settings.relayOnly)
                .commit()
        } catch (_: Exception) {
            false
        }
        healthy = saved
        return saved
    }

    private companion object {
        const val PREFERENCES = "kp_network_privacy_v1"
        const val KEY_MODE = "mode"
        const val KEY_ALLOW_LAN = "allow_lan_when_vpn_required"
        const val KEY_RELAY_ONLY = "relay_only"
    }
}

internal data class DebugNetworkSample(
    val snapshot: DebugEffectiveNetworkSnapshot,
    val network: Network?,
    val linkPropertiesFingerprint: String? = null,
    val inventoryFingerprint: String? = null,
)

/** Canonical, non-sensitive input used only to detect route-affecting network changes. */
internal data class DebugLinkPropertiesFingerprintInput(
    val interfaceName: String?,
    val addresses: List<String>,
    val routes: List<String>,
    val dnsServers: List<String>,
    val domains: String?,
    val privateDnsActive: Boolean,
    val privateDnsServerName: String?,
    val stackedLinks: List<DebugLinkPropertiesFingerprintInput>,
) {
    override fun toString(): String = "DebugLinkPropertiesFingerprintInput([redacted])"
}

internal data class DebugNetworkFingerprintEntry(
    val networkHandle: Long,
    val route: DebugNetworkRouteKind,
    val hasInternet: Boolean,
    val linkProperties: DebugLinkPropertiesFingerprintInput?,
) {
    override fun toString(): String = "DebugNetworkFingerprintEntry([redacted])"
}

/**
 * Stable change detector. It excludes transient signal strength, bandwidth and validated state;
 * address, prefix, route, DNS, effective-default and VPN/transport changes remain significant.
 */
internal object DebugNetworkInventoryFingerprint {
    fun compute(defaultNetworkHandle: Long?, entries: List<DebugNetworkFingerprintEntry>): String =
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

    fun fingerprintLink(properties: DebugLinkPropertiesFingerprintInput): String =
        digest { output -> putLink(output, properties, 0) }

    private fun putLink(
        output: java.security.MessageDigest,
        properties: DebugLinkPropertiesFingerprintInput?,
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

internal fun interface DebugNetworkSnapshotProvider {
    fun read(): DebugNetworkSample
}

internal data class DebugInternetNetworkCapture(
    val generation: Long,
    val network: Network,
    val networkIgnoreMask: Int,
    val relayOnly: Boolean,
)

/** Generation lease for a LAN operation. The exception bit is true only for explicit local policy. */
internal data class DebugLanNetworkCapture(
    val generation: Long,
    val network: Network,
    val networkIgnoreMask: Int,
    val allowPhysicalNetworkException: Boolean,
    val targetHost: String? = null,
)

/** Process-owned policy, effective-default observer, persisted controls and generation counter. */
internal class DebugNetworkPrivacyController(
    context: Context,
    private val onChanged: (DeviceNetworkPrivacyState) -> Unit,
    private val snapshotProvider: DebugNetworkSnapshotProvider = AndroidDebugNetworkSnapshotProvider(context),
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val settingsStore = DebugNetworkPrivacySettingsStore(appContext)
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

    fun captureLan(host: String? = null): DebugLanNetworkCapture? {
        refresh()
        if (host != null && !DebugLanAddress.isAllowed(host)) return null
        return synchronized(lock) {
            if (!settingsStore.healthy || !state.lanAllowed) return@synchronized null
            val vpnRoute = sample.snapshot.isVpn || sample.snapshot.route == DebugNetworkRouteKind.VPN
            val lane = if (vpnRoute) resolveExplicitLanNetwork(host) else {
                val defaultNetwork = sample.network ?: return@synchronized null
                resolveLanRouteForNetwork(defaultNetwork, host, sample.snapshot.route)
            } ?: return@synchronized null
            DebugLanNetworkCapture(
                generation = generation,
                network = lane.network,
                networkIgnoreMask = DebugNetworkPrivacyResolver.networkIgnoreMaskFor(lane.routeKind),
                allowPhysicalNetworkException = vpnRoute && settings.allowLanWhenVpnRequired,
                targetHost = host,
            )
        }
    }

    fun isLanCurrent(capture: DebugLanNetworkCapture): Boolean {
        refresh()
        return synchronized(lock) {
            val vpnRoute = sample.snapshot.isVpn || sample.snapshot.route == DebugNetworkRouteKind.VPN
            generation == capture.generation && state.lanAllowed &&
                (if (vpnRoute) capture.allowPhysicalNetworkException && settings.allowLanWhenVpnRequired
                else sample.network == capture.network)
        }
    }

    fun isCurrentLan(capture: DebugLanNetworkCapture): Boolean = isLanCurrent(capture)

    private fun resolveExplicitLanNetwork(host: String?): LanRoute? {
        if (!settings.allowLanWhenVpnRequired) return null
        val manager = connectivity ?: return null
        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull() ?: return null
        val destination = host?.let { runCatching { java.net.InetAddress.getByName(it) }.getOrNull() }
        if (host != null && destination == null) return null
        var selected: LanRoute? = null
        val physicalCounts = mutableMapOf<DebugNetworkRouteKind, Int>()
        for (network in networks) {
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return null
            val kind = routeKind(caps)
            if (kind == DebugNetworkRouteKind.UNKNOWN || kind == DebugNetworkRouteKind.OTHER) return null
            if (kind !in setOf(DebugNetworkRouteKind.WIFI, DebugNetworkRouteKind.ETHERNET)) continue
            physicalCounts[kind] = (physicalCounts[kind] ?: 0) + 1
            val properties = runCatching { manager.getLinkProperties(network) }.getOrNull() ?: return null
            val matching = destination == null || DebugLanRouteReachability.matches(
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
        selectedRouteKind: DebugNetworkRouteKind,
    ): LanRoute? {
        if (selectedRouteKind !in setOf(DebugNetworkRouteKind.WIFI, DebugNetworkRouteKind.ETHERNET)) return null
        val manager = connectivity ?: return null
        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull() ?: return null
        var sameTypeCount = 0
        for (candidate in networks) {
            val caps = runCatching { manager.getNetworkCapabilities(candidate) }.getOrNull() ?: return null
            val kind = routeKind(caps)
            if (kind == DebugNetworkRouteKind.UNKNOWN || kind == DebugNetworkRouteKind.OTHER) return null
            if (kind == selectedRouteKind) sameTypeCount++
        }
        if (sameTypeCount != 1) return null
        val properties = runCatching { manager.getLinkProperties(network) }.getOrNull() ?: return null
        if (host != null) {
            val destination = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return null
            if (!DebugLanRouteReachability.matches(properties.routes.map { it.destination }, destination)) return null
        }
        return LanRoute(network, selectedRouteKind)
    }

    private data class LanRoute(val network: Network, val routeKind: DebugNetworkRouteKind)

    private fun routeKind(capabilities: NetworkCapabilities): DebugNetworkRouteKind = routeKindFor(capabilities)

    /** Must be called before credentials, DNS, broker, signaling, STUN/TURN, or ICE gathering. */
    fun captureInternet(): DebugInternetNetworkCapture? {
        refresh()
        return synchronized(lock) {
            if (!settingsStore.healthy) return@synchronized null
            val decision = DebugNetworkPrivacyResolver.resolve(settings, sample.snapshot)
            val allowed = decision as? DebugNetworkPrivacyDecision.Allowed ?: return@synchronized null
            val network = sample.network ?: return@synchronized null
            if (!state.internetAllowed) return@synchronized null
            DebugInternetNetworkCapture(generation, network, allowed.networkIgnoreMask, settings.relayOnly)
        }
    }

    fun isCurrent(capture: DebugInternetNetworkCapture): Boolean {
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
            DebugNetworkSample(
                DebugEffectiveNetworkSnapshot(false, false, DebugNetworkRouteKind.UNKNOWN, false, 0, true, false, false),
                null,
            )
        }
        val nextState: DeviceNetworkPrivacyState
        val changed: Boolean
        synchronized(lock) {
            val nextDecision = if (!settingsStore.healthy) {
                DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE)
            } else DebugNetworkPrivacyResolver.resolve(settings, nextSample.snapshot)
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
                android.util.Log.i("KryptoPassRecovery", "phase=network_generation changed=${changes.joinToString("|")}")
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
    private var lastDecision: DebugNetworkPrivacyDecision? = null

    private fun makeStateLocked(): DeviceNetworkPrivacyState {
        val snap = sample.snapshot
        val decision = if (!settingsStore.healthy) {
            DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE)
        } else {
            DebugNetworkPrivacyResolver.resolve(settings, snap)
        }
        val reason = (decision as? DebugNetworkPrivacyDecision.Blocked)?.reason ?: DeviceNetworkBlockReason.NONE
        return DeviceNetworkPrivacyState(
            settings = settings,
            route = snap.route.toUiRoute(),
            vpnDetected = snap.isVpn,
            lanAllowed = !settings.relayOnly &&
                ((!snap.isVpn && snap.route != DebugNetworkRouteKind.VPN &&
                    settings.mode != DeviceNetworkPrivacyMode.REQUIRE_VPN) || settings.allowLanWhenVpnRequired),
            internetAllowed = decision is DebugNetworkPrivacyDecision.Allowed,
            blockReason = reason,
            generation = generation,
        )
    }

    private fun DebugNetworkRouteKind.toUiRoute(): DeviceNetworkRoute = when (this) {
        DebugNetworkRouteKind.NONE -> DeviceNetworkRoute.NONE
        DebugNetworkRouteKind.WIFI -> DeviceNetworkRoute.WIFI
        DebugNetworkRouteKind.CELLULAR -> DeviceNetworkRoute.MOBILE
        DebugNetworkRouteKind.ETHERNET -> DeviceNetworkRoute.ETHERNET
        DebugNetworkRouteKind.VPN -> DeviceNetworkRoute.VPN
        DebugNetworkRouteKind.OTHER -> DeviceNetworkRoute.OTHER
        DebugNetworkRouteKind.UNKNOWN -> DeviceNetworkRoute.UNKNOWN
    }
}

private class AndroidDebugNetworkSnapshotProvider(context: Context) : DebugNetworkSnapshotProvider {
    private val connectivity = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override fun read(): DebugNetworkSample {
        val manager = connectivity ?: return DebugNetworkSample(
            DebugEffectiveNetworkSnapshot(false, false, DebugNetworkRouteKind.UNKNOWN, false, 0, true, false), null,
        )
        val default = runCatching { manager.activeNetwork }.getOrNull()
        val defaultCaps = default?.let { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
        val route = defaultCaps?.let(::routeKind) ?: if (default == null) DebugNetworkRouteKind.NONE else DebugNetworkRouteKind.UNKNOWN
        val hasInternet = defaultCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isVpn = defaultCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val linkProperties = default?.let { runCatching { manager.getLinkProperties(it) }.getOrNull() }
        val linkPropertiesInput = linkProperties?.let(::linkPropertiesFingerprintInput)
        val linkFingerprint = linkPropertiesInput?.let(DebugNetworkInventoryFingerprint::fingerprintLink)

        val networks = runCatching {
            @Suppress("DEPRECATION")
            manager.allNetworks.toList()
        }.getOrNull()
        if (networks == null) {
            return DebugNetworkSample(
                DebugEffectiveNetworkSnapshot(default != null, hasInternet, route, isVpn, 0, true, false, false),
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
        val fingerprintEntries = ArrayList<DebugNetworkFingerprintEntry>(networks.size)
        networks.forEach { network ->
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
            if (caps == null) {
                inventoryKnown = false
                fingerprintEntries += DebugNetworkFingerprintEntry(
                    network.networkHandle,
                    DebugNetworkRouteKind.UNKNOWN,
                    hasInternet = false,
                    linkProperties = null,
                )
                return@forEach
            }
            val properties = runCatching { manager.getLinkProperties(network) }.getOrNull()
            if (properties == null) linkPropertiesKnown = false
            val kind = routeKind(caps)
            val networkHasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            fingerprintEntries += DebugNetworkFingerprintEntry(
                networkHandle = network.networkHandle,
                route = kind,
                hasInternet = networkHasInternet,
                linkProperties = properties?.let(::linkPropertiesFingerprintInput),
            )
            if (kind == DebugNetworkRouteKind.UNKNOWN || kind == DebugNetworkRouteKind.OTHER) unknownInternet = true
            if (kind == route) sameRouteCount += 1
        }
        val inventoryFingerprint = DebugNetworkInventoryFingerprint.compute(
            defaultNetworkHandle = default?.networkHandle,
            entries = fingerprintEntries,
        )
        return DebugNetworkSample(
            DebugEffectiveNetworkSnapshot(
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

    private fun routeKind(capabilities: NetworkCapabilities): DebugNetworkRouteKind = routeKindFor(capabilities)

    private fun linkPropertiesFingerprintInput(
        properties: android.net.LinkProperties,
    ): DebugLinkPropertiesFingerprintInput {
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
        val privateDnsActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && properties.isPrivateDnsActive
        val privateDnsServerName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            properties.privateDnsServerName
        } else null
        return DebugLinkPropertiesFingerprintInput(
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

private fun routeKindFor(capabilities: NetworkCapabilities): DebugNetworkRouteKind {
    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return DebugNetworkRouteKind.VPN
    val physical = buildList {
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(DebugNetworkRouteKind.WIFI)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(DebugNetworkRouteKind.CELLULAR)
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(DebugNetworkRouteKind.ETHERNET)
    }
    if (physical.size == 1) return physical.single()
    if (physical.size > 1) return DebugNetworkRouteKind.UNKNOWN
    return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)
    ) DebugNetworkRouteKind.OTHER else DebugNetworkRouteKind.UNKNOWN
}
