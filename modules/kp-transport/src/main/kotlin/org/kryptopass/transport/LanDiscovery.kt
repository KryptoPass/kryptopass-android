package org.kryptopass.transport

import org.kryptopass.net.LanAddress
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.util.Log
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.Locale

/** An untrusted discovery result. Discovery never grants identity or connection trust. */
data class LanPeerEndpoint(
    val serviceName: String,
    val host: String,
    val port: Int,
    /** Present only for the persistent Desktop recovery service. */
    val mode: String? = null,
    /** Untrusted mDNS hint; callers must still validate the complete identity against trust. */
    val deviceIdHint: String? = null,
)

/** Debug-only mDNS discovery for KryptoPass WebRTC endpoints. */
class LanDiscovery(
    context: Context,
    private val listener: Listener,
    /** Optional canonical Desktop DeviceId filter for recovery discovery. */
    private val deviceIdHint: String? = null,
) : AutoCloseable {
    interface Listener {
        fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>)

        /** Called after Android reports discovery active; useful for bounded restart policy. */
        fun onDiscoveryStarted() = Unit

        /** Deliberately carries no peer-controlled name, address, or exception text. */
        fun onError()
    }

    private data class ResolveRequest(
        val generation: Int,
        val key: String,
        val serviceInfo: NsdServiceInfo,
    )

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleLock = Any()
    private var started = false
    private var closed = false
    private var generation = 0
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var discoveryRunning = false
    private var discoveryStartTimeout: Runnable? = null
    private var resolveTimeout: Runnable? = null

    // All resolution state is owned by the main thread. At most sixteen services are retained.
    private val resolveQueue = ArrayDeque<ResolveRequest>()
    private val trackedRequests = LinkedHashMap<String, ResolveRequest>()
    private var activeResolve: ResolveRequest? = null
    private val endpoints = LinkedHashMap<String, LanPeerEndpoint>()
    private var diagnosticEvents = 0
    private var directQuery: MdnsQuery? = null
    /** Removes each endpoint our own query stops hearing from. */
    private val directExpiry = HashMap<String, Runnable>()

    init {
        require(deviceIdHint == null || isValidDeviceIdHint(deviceIdHint))
    }

    /** Starts discovery explicitly. Repeated calls while running have no effect. */
    fun start() {
        val requestedGeneration = synchronized(lifecycleLock) {
            if (closed || started) return
            started = true
            ++generation
        }
        mainHandler.post { startOnMain(requestedGeneration) }
    }

    override fun close() {
        val listenerToStop = synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            started = false
            ++generation
            discoveryListener.also { discoveryListener = null }
        }
        mainHandler.post {
            val hadEndpoints = clearDiscoveryState()
            if (listenerToStop != null) stopServiceDiscovery(listenerToStop)
            if (hadEndpoints) notifyEndpointsChanged()
        }
    }

    private fun startOnMain(requestedGeneration: Int) {
        if (!isCurrent(requestedGeneration)) return
        diagnostic(Stage.START_REQUESTED)
        directQuery?.close()
        directQuery = MdnsQuery("${SERVICE_TYPE}local") { instance, sender ->
            mainHandler.post { onDirectAnswerOnMain(requestedGeneration, instance, sender) }
        }.also(MdnsQuery::start)
        val manager = nsdManager
        if (manager == null) {
            failGeneration(requestedGeneration, null)
            return
        }

        val nsdListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                mainHandler.post {
                    if (isCurrentListener(requestedGeneration, this)) {
                        discoveryRunning = true
                        diagnostic(Stage.STARTED)
                        try {
                            listener.onDiscoveryStarted()
                        } catch (_: Exception) {
                            // A failed owner callback must not unwind Android's NSD callback.
                        }
                        discoveryStartTimeout?.let(mainHandler::removeCallbacks)
                        discoveryStartTimeout = null
                    }
                }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                mainHandler.post {
                    if (isCurrentListener(requestedGeneration, this)) diagnostic(Stage.START_FAILED)
                    failGeneration(requestedGeneration, this)
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                mainHandler.post {
                    if (isCurrentListener(requestedGeneration, this) && discoveryRunning) {
                        failGeneration(requestedGeneration, this)
                    }
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                mainHandler.post { failGeneration(requestedGeneration, this) }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                mainHandler.post { onServiceFoundOnMain(requestedGeneration, this, serviceInfo) }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                mainHandler.post { onServiceLostOnMain(requestedGeneration, this, serviceInfo) }
            }
        }

        synchronized(lifecycleLock) {
            if (closed || !started || generation != requestedGeneration) return
            discoveryListener = nsdListener
        }
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, nsdListener)
            val timeout = Runnable {
                if (isCurrentListener(requestedGeneration, nsdListener) && !discoveryRunning) {
                    failGeneration(requestedGeneration, nsdListener)
                }
            }
            discoveryStartTimeout = timeout
            mainHandler.postDelayed(timeout, DISCOVERY_START_TIMEOUT_MS)
        } catch (_: Exception) {
            failGeneration(requestedGeneration, nsdListener)
        }
    }

    private fun onServiceFoundOnMain(
        requestedGeneration: Int,
        expectedListener: NsdManager.DiscoveryListener,
        serviceInfo: NsdServiceInfo,
    ) {
        if (!isCurrentListener(requestedGeneration, expectedListener) || !isExpectedType(serviceInfo)) {
            return
        }
        val name = serviceInfo.serviceName ?: return
        if (name.isBlank() || name.length > MAX_SERVICE_NAME_CHARS) return
        val key = serviceKey(serviceInfo)
        if (key in endpoints || key in trackedRequests || endpoints.size >= MAX_ENDPOINTS) return
        if (trackedRequests.size >= MAX_TRACKED_RESOLVES) return

        // Discovery identifies an instance; TXT attributes are validated only after resolution.
        diagnostic(Stage.FOUND)
        val request = ResolveRequest(requestedGeneration, key, serviceInfo)
        trackedRequests[key] = request
        resolveQueue.addLast(request)
        resolveNextOnMain()
    }

    private fun onServiceLostOnMain(
        requestedGeneration: Int,
        expectedListener: NsdManager.DiscoveryListener,
        serviceInfo: NsdServiceInfo,
    ) {
        if (!isCurrentListener(requestedGeneration, expectedListener)) return
        val key = serviceKey(serviceInfo)
        val tracked = trackedRequests.remove(key)
        if (tracked != null) resolveQueue.remove(tracked)
        if (endpoints.remove(key) != null) {
            Log.i(LOG_TAG, "NSD LOST known=${endpoints.size}")
            notifyEndpointsChanged()
        }
        resolveNextOnMain()
    }

    private fun resolveNextOnMain() {
        if (activeResolve != null) return
        while (resolveQueue.isNotEmpty()) {
            val request = resolveQueue.removeFirst()
            if (trackedRequests[request.key] !== request || !isCurrent(request.generation)) continue
            activeResolve = request
            val timeout = Runnable {
                if (activeResolve === request) diagnostic(Stage.RESOLVE_TIMED_OUT)
                finishResolveOnMain(request, null)
            }
            resolveTimeout = timeout
            mainHandler.postDelayed(timeout, RESOLVE_TIMEOUT_MS)
            try {
                checkNotNull(nsdManager).resolveService(
                    request.serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            mainHandler.post {
                                if (activeResolve === request) diagnostic(Stage.RESOLVE_FAILED)
                                finishResolveOnMain(request, null)
                            }
                        }

                        override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                            mainHandler.post { finishResolveOnMain(request, resolvedInfo) }
                        }
                    },
                )
            } catch (_: Exception) {
                finishResolveOnMain(request, null)
            }
            return
        }
    }

    private fun finishResolveOnMain(request: ResolveRequest, resolvedInfo: NsdServiceInfo?) {
        if (activeResolve !== request) return
        resolveTimeout?.let(mainHandler::removeCallbacks)
        resolveTimeout = null
        activeResolve = null
        val isStillTracked = trackedRequests[request.key] === request
        if (isStillTracked) trackedRequests.remove(request.key)

        if (isStillTracked && isCurrent(request.generation)) {
            val attributes = resolvedInfo?.let(::validatedAttributes)
            if (resolvedInfo != null && attributes != null) {
                val source = request.serviceInfo
                val name = resolvedInfo.serviceName
                val addresses = if (Build.VERSION.SDK_INT >= 34) resolvedInfo.hostAddresses
                    else listOfNotNull(resolvedInfo.host)
                val address = addresses.take(8).mapNotNull { it.hostAddress }
                    .filter(LanAddress::isAllowed)
                    .maxByOrNull(::lanPriority)
                val port = resolvedInfo.port
                val invalidReason = when {
                    name != source.serviceName || name.isNullOrBlank() || name.length > MAX_SERVICE_NAME_CHARS -> Stage.NAME_MISMATCH
                    !isExpectedType(resolvedInfo) -> Stage.TYPE_MISMATCH
                    address.isNullOrEmpty() -> Stage.NO_LAN_ADDRESS
                    port !in 1..65535 -> Stage.INVALID_PORT
                    else -> null
                }
                if (invalidReason == null) {
                    val resolvedAddress = checkNotNull(address)
                    val resolvedName = checkNotNull(name)
                    val endpoint = LanPeerEndpoint(
                        serviceName = resolvedName,
                        host = resolvedAddress,
                        port = port,
                        mode = attributes.mode,
                        deviceIdHint = attributes.deviceId,
                    )
                    if (endpoints.size < MAX_ENDPOINTS || request.key in endpoints) {
                        val previous = endpoints.put(request.key, endpoint)
                        diagnostic(Stage.RESOLVED)
                        Log.i(LOG_TAG, "NSD endpoint mode=${attributes.mode ?: "pairing"} port=$port" +
                            " known=${endpoints.size} replaced=${previous != null}")
                        if (previous != endpoint) notifyEndpointsChanged()
                    }
                } else {
                    diagnostic(invalidReason)
                }
            } else if (resolvedInfo != null) {
                diagnostic(Stage.INVALID_ATTRIBUTES)
            }
        }
        resolveNextOnMain()
    }

    private fun failGeneration(
        requestedGeneration: Int,
        expectedListener: NsdManager.DiscoveryListener?,
    ) {
        if (continueWithDirectQuery(requestedGeneration, expectedListener)) return
        val listenerToStop = synchronized(lifecycleLock) {
            if (closed || !started || generation != requestedGeneration ||
                (expectedListener != null && discoveryListener !== expectedListener)
            ) {
                return
            }
            started = false
            discoveryRunning = false
            ++generation
            discoveryListener.also { discoveryListener = null }
        }
        val hadEndpoints = clearDiscoveryState()
        if (listenerToStop != null) stopServiceDiscovery(listenerToStop)
        if (hadEndpoints) notifyEndpointsChanged()
        notifyError()
    }

    /** Android's discovery failed: drops only it while our own query can still reach the LAN. */
    private fun continueWithDirectQuery(
        requestedGeneration: Int,
        expectedListener: NsdManager.DiscoveryListener?,
    ): Boolean {
        val query = directQuery ?: return false
        val wasRunning = discoveryRunning
        val listenerToStop = synchronized(lifecycleLock) {
            if (closed || !started || generation != requestedGeneration || discoveryListener !== expectedListener) return false
            if (query.failing) {
                Log.w(LOG_TAG, "Discovery stopped: Android discovery and the direct query both fail")
                return false
            }
            discoveryListener.also { discoveryListener = null }
        }
        Log.w(LOG_TAG, "Android discovery failed running=$wasRunning; continuing with the direct query")
        discoveryRunning = false
        discoveryStartTimeout?.let(mainHandler::removeCallbacks)
        discoveryStartTimeout = null
        resolveTimeout?.let(mainHandler::removeCallbacks)
        resolveTimeout = null
        resolveQueue.clear()
        trackedRequests.clear()
        activeResolve = null
        if (listenerToStop != null) stopServiceDiscovery(listenerToStop)
        // Nothing would report these as lost any more.
        if (endpoints.keys.retainAll(directExpiry.keys)) notifyEndpointsChanged()
        if (!wasRunning) try {
            listener.onDiscoveryStarted()
        } catch (_: Exception) {
            // A failed owner callback must not unwind discovery.
        }
        return true
    }

    /** An answer to our own query; it takes the same checks as one from Android. */
    private fun onDirectAnswerOnMain(requestedGeneration: Int, instance: MdnsInstance, sender: String) {
        if (!isCurrent(requestedGeneration)) return
        val key = "${SERVICE_TYPE.trimEnd('.')}\u0000${instance.name}"
        if (instance.leaving) {
            directExpiry.remove(key)?.let(mainHandler::removeCallbacks)
            if (endpoints.remove(key) != null) notifyEndpointsChanged()
            return
        }
        val attributes = validatedAttributes(instance.attributes) ?: return
        val allowed = instance.addresses.take(8).filter(LanAddress::isAllowed)
        // The address that answered is reachable from here; the others may belong to other networks.
        val host = sender.takeIf(allowed::contains) ?: allowed.maxByOrNull(::lanPriority) ?: return
        if (instance.name.isBlank() || instance.name.length > MAX_SERVICE_NAME_CHARS || instance.port !in 1..65535) return
        if (endpoints.size >= MAX_ENDPOINTS && key !in endpoints) return
        directExpiry.remove(key)?.let(mainHandler::removeCallbacks)
        val expiry = Runnable {
            directExpiry.remove(key)
            if (endpoints.remove(key) != null) notifyEndpointsChanged()
        }
        directExpiry[key] = expiry
        mainHandler.postDelayed(expiry, DIRECT_LIFETIME_MS)
        val endpoint = LanPeerEndpoint(instance.name, host, instance.port, attributes.mode, attributes.deviceId)
        if (endpoints.put(key, endpoint) != endpoint) {
            Log.i(LOG_TAG, "Direct mDNS endpoint mode=${attributes.mode ?: "pairing"} port=${instance.port} known=${endpoints.size}")
            notifyEndpointsChanged()
        }
    }

    private fun clearDiscoveryState(): Boolean {
        directQuery?.close()
        directQuery = null
        directExpiry.values.forEach(mainHandler::removeCallbacks)
        directExpiry.clear()
        val hadEndpoints = endpoints.isNotEmpty()
        discoveryStartTimeout?.let(mainHandler::removeCallbacks)
        discoveryStartTimeout = null
        resolveTimeout?.let(mainHandler::removeCallbacks)
        resolveTimeout = null
        resolveQueue.clear()
        trackedRequests.clear()
        activeResolve = null
        endpoints.clear()
        return hadEndpoints
    }

    private fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) {
        try {
            nsdManager?.stopServiceDiscovery(listener)
        } catch (_: Exception) {
            // A stop may race a system-side failure; peer-controlled details are never surfaced.
        }
    }

    private fun notifyEndpointsChanged() {
        val snapshot = endpoints.values.toList()
        try {
            listener.onEndpointsChanged(snapshot)
        } catch (_: Exception) {
            // Keep app callbacks from escaping into Android's NSD callback thread.
        }
    }

    private fun notifyError() {
        try {
            listener.onError()
        } catch (_: Exception) {
            // The public callback intentionally exposes no NSD or peer strings.
        }
    }

    private fun isCurrent(requestedGeneration: Int): Boolean = synchronized(lifecycleLock) {
        !closed && started && generation == requestedGeneration
    }

    private fun isCurrentListener(
        requestedGeneration: Int,
        expectedListener: NsdManager.DiscoveryListener,
    ): Boolean = synchronized(lifecycleLock) {
        !closed && started && generation == requestedGeneration && discoveryListener === expectedListener
    }

    private fun validatedAttributes(serviceInfo: NsdServiceInfo): ValidatedAttributes? =
        validatedAttributes(serviceInfo.attributes.mapValues { it.value?.toString(Charsets.UTF_8).orEmpty() })

    private fun validatedAttributes(attributes: Map<String, String>): ValidatedAttributes? {
        return try {
            val version = attributes[ATTRIBUTE_VERSION]
            val transport = attributes[ATTRIBUTE_TRANSPORT]
            if (version != ATTRIBUTE_VERSION_VALUE || transport != ATTRIBUTE_TRANSPORT_VALUE) return null
            val mode = attributes[ATTRIBUTE_MODE]
            val device = attributes[ATTRIBUTE_DEVICE]
            // Only linked devices are looked for; an invitation travels by QR or code.
            if (mode != RESUME_MODE || device == null || !isValidDeviceIdHint(device)) return null
            if (deviceIdHint != null && deviceIdHint != device) return null
            ValidatedAttributes(mode, device)
        } catch (_: Exception) {
            null
        }
    }

    private fun isValidDeviceIdHint(value: String): Boolean =
        DEVICE_ID_HINT.matches(value) && value.any { it != '0' }

    private fun serviceKey(serviceInfo: NsdServiceInfo): String =
        "${normalizeType(serviceInfo.serviceType)}\u0000${serviceInfo.serviceName}"

    private fun isExpectedType(serviceInfo: NsdServiceInfo): Boolean =
        normalizeType(serviceInfo.serviceType) == SERVICE_TYPE.trimEnd('.')

    private fun normalizeType(type: String?): String =
        type.orEmpty().trim('.').lowercase(Locale.ROOT).removeSuffix(".local")

    private fun diagnostic(stage: Stage) {
        if (diagnosticEvents >= MAX_DIAGNOSTIC_EVENTS) return
        diagnosticEvents++
        Log.i(LOG_TAG, "NSD ${stage.name}")
    }

    private enum class Stage {
        START_REQUESTED, STARTED, START_FAILED, FOUND, RESOLVED,
        RESOLVE_FAILED, RESOLVE_TIMED_OUT, INVALID_ATTRIBUTES,
        NAME_MISMATCH, TYPE_MISMATCH, NO_LAN_ADDRESS, INVALID_PORT,
    }

    private data class ValidatedAttributes(val mode: String?, val deviceId: String?)

    private companion object {
        const val LOG_TAG = "KryptoPassLan"
        const val MAX_DIAGNOSTIC_EVENTS = 32
        const val SERVICE_TYPE = "_kryptopass._tcp."
        const val ATTRIBUTE_VERSION = "v"
        const val ATTRIBUTE_VERSION_VALUE = "1"
        const val ATTRIBUTE_TRANSPORT = "transport"
        const val ATTRIBUTE_TRANSPORT_VALUE = "webrtc"
        const val ATTRIBUTE_MODE = "mode"
        const val ATTRIBUTE_DEVICE = "device"
        const val RESUME_MODE = "resume"
        val DEVICE_ID_HINT = Regex("[0-9a-f]{64}")
        const val MAX_TRACKED_RESOLVES = 16
        const val MAX_ENDPOINTS = 16
        const val MAX_SERVICE_NAME_CHARS = 128
        const val DISCOVERY_START_TIMEOUT_MS = 15_000L
        const val RESOLVE_TIMEOUT_MS = 5_000L
        /** Three missed rounds of our own query. */
        const val DIRECT_LIFETIME_MS = 32_000L
    }
}
