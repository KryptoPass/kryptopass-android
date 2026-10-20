package org.kryptopass.android.pairing


import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okio.ByteString
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.ui.DeviceInvitationPreview
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.DecodedMessage
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.AuthorizedDeviceIdentity
import org.kryptopass.devicecore.DeviceConnectionState
import org.kryptopass.devicecore.DeviceConnectionStatus
import org.kryptopass.devicecore.DeviceDirectory
import org.kryptopass.devicecore.DeviceDisconnectReason
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceRecoveryInfo
import org.kryptopass.devicecore.DeviceRuntimeMetadata
import org.kryptopass.devicecore.DeviceSnapshot
import org.kryptopass.devicecore.DeviceSubscription
import org.kryptopass.pairinglab.EstablishedSession
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LabPublicIdentity
import org.kryptopass.pairinglab.LocalApproval
import org.kryptopass.pairinglab.LocalDecision
import org.kryptopass.pairinglab.PairingLabCancellation
import org.kryptopass.pairinglab.PairingLabClient
import org.kryptopass.pairinglab.PairingLabErrorCode
import org.kryptopass.pairinglab.PairingLabException
import org.kryptopass.pairinglab.PairingLabListener
import org.kryptopass.pairinglab.PairingLabState
import org.kryptopass.pairinglab.PairingLabTransportError
import org.kryptopass.pairinglab.PairingLabTransportException
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong

enum class PairingLabUiStatus {
    NO_PROFILE,
    PROFILE_READY,
    PROFILE_ERROR,
    TRUST_ERROR,
    LOADING_PROFILE,
    MAINTENANCE,
    CONNECTING,
    HANDSHAKE,
    VERIFYING_IDENTITY,
    AWAITING_SAS,
    CONFIRMING,
    SAVING_TRUST,
    TRUSTED,
    RECONNECTED,
    REJECTED,
    EXPIRED,
    CANCELLED,
    TIMED_OUT,
    INVALID_CODE,
    WRONG_DEVICE,
    NEEDS_PAIRING,
    FAILED,
    CONNECTION_ERROR,
    CLOSING,
    CLOSED,
}

/** Close reason carried by the authenticated active-session message. */
enum class SessionCloseReason(val wireValue: Int) {
    USER_REQUESTED(1),
    APP_CLOSING(2),
    SUPERSEDED(3),
    TRUST_REVOKED(4),
    PROTOCOL_ERROR(5),
}

/** Explicit handle for the sustained session retained after pairing succeeds. */
class SessionHandle internal constructor(
    val deviceId: DeviceId,
    val generation: Long,
    private val isActiveProvider: () -> Boolean,
    private val disconnectRequest: (SessionCloseReason) -> Unit,
) {
    val isActive: Boolean
        get() = isActiveProvider()

    fun disconnect(reason: SessionCloseReason = SessionCloseReason.USER_REQUESTED) = disconnectRequest(reason)
}

/** Lifecycle-owned runner/controller for the debug-only emulator pairing screen. */
class DebugPairingController(
    context: Context,
    private val ui: Ui,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-controller").apply { isDaemon = true }
    },
    instrumentedTestProfile: ProfileId? = null,
) : AutoCloseable {
    interface Ui {
        fun onStatus(status: PairingLabUiStatus)

        fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision>
    }

    private val appContext = context.applicationContext
    private val identityStore = DebugPairingIdentityStore(appContext)
    private val recoveryMetadata = DebugRecoveryMetadataStore(
        appContext,
        instrumentedTestProfile?.value ?: DebugPairingIdentityStore.EMULATOR_PROFILE_NAME,
    )
    private val instrumentedTestMode = instrumentedTestProfile != null
    // Instrumented regressions use separate identity/Keystore/trust records, never the user's profile.
    private val profileId = instrumentedTestProfile?.also {
        require(it.value.startsWith(DebugPairingIdentityStore.TEST_PROFILE_PREFIX))
    } ?: parseProfileId(DebugPairingIdentityStore.EMULATOR_PROFILE_NAME)
    private val closed = AtomicBoolean(false)
    private val sessionWorker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-session").apply { isDaemon = true }
    }
    private val durableRecoveryWorker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-durable-resume").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusRevision = AtomicLong()
    private val nextSessionGeneration = AtomicLong()
    private val operationLock = Any()
    private var operation: Operation? = null
    private var deviceDirectory: DeviceDirectory? = null
    private var deviceDirectorySubscription: DeviceSubscription? = null
    private var activeSession: SessionRuntime? = null
    private var durableDiscovery: DebugDurableRecoveryDiscovery? = null
    private var internetNetworkMonitor: DebugInternetNetworkMonitor? = null
    private val recoverySignal = DebugRecoverySignal()
    private val durableEndpoints = LinkedHashMap<String, LanPeerEndpoint>()
    private val pendingManualReconnectIds = LinkedHashSet<String>()
    private val pendingManualGenerations = LinkedHashMap<String, Long>()
    private val manualReconnectTimeouts = LinkedHashMap<String, Runnable>()
    private val blockedDurablePeerIds = LinkedHashSet<String>()
    private val autoTriedEndpointKeys = LinkedHashSet<String>()
    private var durableAttempt: DurableRecoveryAttempt? = null
    private var resumeRequested = false
    @Volatile
    private var internetAvailable = false
    private val deviceObservers = LinkedHashMap<Long, DeviceObserverSlot>()
    private var nextDeviceObserverId = 1L
    @Volatile
    private var profileReady = false
    @Volatile
    private var profileAbsent = false
    fun isProfileMissing(): Boolean = profileAbsent

    /** Parses only bounded invitation metadata; it never opens a transport or retains its secrets. */
    fun inspectInvitation(code: String): DeviceInvitationPreview? {
        if (closed.get()) return null
        var bootstrap: DebugPairingBootstrap? = null
        return try {
            when (val parsed = DebugPairingBootstrapParser.parse(code)) {
                is BootstrapParseResult.Failure -> null
                is BootstrapParseResult.Success -> {
                    bootstrap = parsed.value
                    DeviceInvitationPreview(
                        host = parsed.value.host,
                        port = parsed.value.port,
                        reconnect = parsed.value is DebugPairingBootstrap.Reconnect,
                        relayOrigin = parsed.value.relayOrigin,
                    )
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            bootstrap?.close()
        }
    }

    init {
        requireDebugBuild()
        refreshProfileState()
    }

    /** Current immutable authorized-device snapshot, or null until the debug profile is loaded. */
    fun devicesSnapshot(): DeviceSnapshot? = synchronized(operationLock) { deviceDirectory?.snapshot() }

    /** Idempotent application-resume entry point. It only reloads existing identity/trust. */
    fun resumeConnections() {
        if (closed.get() || instrumentedTestMode) return
        var loadExisting = false
        var startDiscovery = false
        synchronized(operationLock) {
            val currentOperation = operation
            if (currentOperation != null) {
                if (currentOperation.profileLoad) resumeRequested = true
                return
            }
            resumeRequested = true
            if (profileReady) startDiscovery = true else loadExisting = true
        }
        if (startDiscovery) {
            startInternetNetworkMonitor()
            startDurableRecoveryDiscovery()
            startCachedAutomaticResumes()
        }
        if (loadExisting) refreshProfileState()
    }

    /** Starts a manual durable resume only for a peer already present in the validated directory. */
    fun reconnectDevice(deviceId: DeviceId): Boolean {
        if (closed.get() || instrumentedTestMode) return false
        val idBytes = deviceId.copyBytes()
        val idHex = idBytes.toLowerHex()
        try {
            synchronized(operationLock) {
                if (!profileReady || operation != null || activeSession != null || durableAttempt != null) return false
                val directory = deviceDirectory ?: return false
                if (directory.snapshot().devices.none { it.deviceId == deviceId }) return false
                // A deliberate user retry may start a fresh, trust-checked episode after a prior
                // bounded attempt stopped. Passive lifecycle starts never clear this block.
                blockedDurablePeerIds.remove(idHex)
                autoTriedEndpointKeys.removeAll { it.startsWith("$idHex|") }
                val generation = nextSessionGeneration.incrementAndGet()
                if (generation <= 0L || !directory.beginSession(idBytes, generation)) return false
                pendingManualGenerations[idHex] = generation
                directory.updateConnectionState(
                    idBytes,
                    generation,
                    DeviceConnectionState(DeviceConnectionStatus.RECONNECTING, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
                pendingManualReconnectIds += idHex
                scheduleManualReconnectTimeoutLocked(idHex)
            }
            postStatus(PairingLabUiStatus.CONNECTING)
            val endpoint = synchronized(operationLock) { durableEndpoints[idHex] }
            val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() }
            val localId = snapshot?.localDeviceId?.copyBytes()
            val cachedRoute = try {
                if (localId == null) null else recoveryMetadata.find(deviceId, localId)
            } finally {
                localId?.fill(0)
            }
            val cachedRecoveryEndpoint = cachedRoute?.toRecoveryEndpoint(allowDisabled = true)
            if (cachedRecoveryEndpoint?.isInternetMode == true) {
                if (!startRecoveryReconnect(deviceId, cachedRecoveryEndpoint, manual = true)) {
                    val alreadyStarted = synchronized(operationLock) {
                        durableAttempt?.deviceId == deviceId || activeSession?.deviceId == deviceId
                    }
                    if (!alreadyStarted) {
                        finishPendingManualReconnect(idHex)
                        return false
                    }
                }
                return true
            }
            val selectedEndpoint = endpoint ?: cachedRoute?.toLanPeerEndpoint(allowDisabled = true)
            if (selectedEndpoint != null && hasLanPermission()) {
                if (!startDurableReconnect(deviceId, selectedEndpoint, manual = true)) {
                    val alreadyStarted = synchronized(operationLock) {
                        durableAttempt?.deviceId == deviceId || activeSession?.deviceId == deviceId
                    }
                    if (!alreadyStarted) {
                        finishPendingManualReconnect(idHex)
                        return false
                    }
                }
            } else {
                val started = startDurableRecoveryDiscovery()
                if (!started) {
                    finishPendingManualReconnect(idHex)
                    return false
                }
                synchronized(operationLock) { durableDiscovery }?.restart()
            }
            return true
        } finally {
            idBytes.fill(0)
        }
    }

    /** Lets the UI avoid a local-network permission prompt for a saved relay route. */
    fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean {
        val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return true
        val localId = snapshot.localDeviceId.copyBytes()
        return try {
            recoveryMetadata.find(deviceId, localId)?.let { it.relayOrigin != null && it.roomHex != null } != true
        } finally {
            localId.fill(0)
        }
    }

    private fun scheduleManualReconnectTimeoutLocked(idHex: String) {
        cancelManualReconnectTimeoutLocked(idHex)
        val timeout = Runnable { finishPendingManualReconnect(idHex) }
        manualReconnectTimeouts[idHex] = timeout
        mainHandler.postDelayed(timeout, MANUAL_DISCOVERY_TIMEOUT_MILLIS)
    }

    private fun cancelManualReconnectTimeoutLocked(idHex: String) {
        manualReconnectTimeouts.remove(idHex)?.let(mainHandler::removeCallbacks)
    }

    private fun finishPendingManualReconnect(idHex: String) {
        val (expired, generation) = synchronized(operationLock) {
            cancelManualReconnectTimeoutLocked(idHex)
            val wasPending = pendingManualReconnectIds.remove(idHex)
            val pendingGeneration = pendingManualGenerations.remove(idHex)
            wasPending to pendingGeneration
        }
        if (expired) {
            val idBytes = parseDeviceIdHex(idHex)?.copyBytes()
            if (idBytes != null && generation != null) {
                try {
                    deviceDirectory?.updateConnectionState(
                        idBytes,
                        generation,
                        DeviceConnectionState(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
                    )
                } finally {
                    idBytes.fill(0)
                }
            }
            val notifyUi = !closed.get() && synchronized(operationLock) { operation == null }
            if (notifyUi) postStatus(PairingLabUiStatus.CONNECTION_ERROR)
        }
    }

    private fun startDurableRecoveryDiscovery(): Boolean {
        if (closed.get() || instrumentedTestMode || !profileReady || !hasLanPermission()) return false
        if (synchronized(operationLock) { operation?.maintenance == true }) return false
        val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return false
        val localId = snapshot.localDeviceId.copyBytes()
        val hasEligiblePeer = try {
            snapshot.devices.any { peer ->
                val id = peer.deviceId
                val idHex = deviceIdHex(id)
                val manual = synchronized(operationLock) { idHex in pendingManualReconnectIds }
                val blocked = synchronized(operationLock) { idHex in blockedDurablePeerIds }
                manual || (!blocked && recoveryMetadata.allowsAutomaticResume(id, localId))
            }
        } finally {
            localId.fill(0)
        }
        if (!hasEligiblePeer) return false

        val monitor = synchronized(operationLock) {
            durableDiscovery?.let { return true }
            DebugDurableRecoveryDiscovery(
                appContext,
                object : DebugDurableRecoveryDiscovery.Listener {
                    override fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>) =
                        onDurableEndpointsChanged(endpoints)

                    override fun onDiscoveryError() = Unit

                    override fun onDiscoveryStarted() {
                        onDurableEndpointsChanged(synchronized(operationLock) { durableEndpoints.values.toList() })
                    }

                    override fun onNetworkChanged() {
                        synchronized(operationLock) {
                            // A real LAN transition starts another bounded episode. Human and
                            // identity-error blocks remain independent of routing retries.
                            autoTriedEndpointKeys.clear()
                            durableEndpoints.clear()
                        }
                        startCachedAutomaticResumes()
                    }
                },
            ).also { durableDiscovery = it }
        }
        monitor.start()
        return true
    }

    private fun startInternetNetworkMonitor() {
        if (closed.get() || instrumentedTestMode) return
        val monitor = synchronized(operationLock) {
            internetNetworkMonitor?.let { return }
            DebugInternetNetworkMonitor(appContext) { hasInternet ->
                recoverySignal.publishNetworkEvent(hasInternet)
                internetAvailable = hasInternet
                val active = synchronized(operationLock) { activeSession }
                active?.requestNetworkProbe()
                recoveryLog("network", if (hasInternet) "available" else "offline", 0L)
                if (hasInternet) {
                    synchronized(operationLock) {
                        autoTriedEndpointKeys.removeAll { "|internet|" in it }
                    }
                    startCachedAutomaticResumes()
                }
            }.also { internetNetworkMonitor = it }
        }
        monitor.start()
    }

    private fun onDurableEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
        val valid = DebugRecoveryEndpointSelection.selectByDeviceId(endpoints)
        val active: SessionRuntime?
        val attempt: DurableRecoveryAttempt?
        synchronized(operationLock) {
            val newlyVisible = valid.keys - durableEndpoints.keys
            for (idHex in newlyVisible) {
                if (activeSession?.deviceId?.let(::deviceIdHex) != idHex &&
                    durableAttempt?.deviceId?.let(::deviceIdHex) != idHex
                ) {
                    autoTriedEndpointKeys.removeAll { it.startsWith("$idHex|") }
                }
            }
            durableEndpoints.clear()
            durableEndpoints.putAll(valid)
            active = activeSession
            attempt = durableAttempt
        }
        valid.forEach { (idHex, endpoint) ->
            active?.takeIf { deviceIdHex(it.deviceId) == idHex }?.updateDurableEndpoint(endpoint)
            attempt?.takeIf { deviceIdHex(it.deviceId) == idHex }?.updateEndpoint(endpoint)
            val deviceId = parseDeviceIdHex(idHex) ?: return@forEach
            val manualAndAllowed = synchronized(operationLock) {
                idHex in pendingManualReconnectIds && idHex !in blockedDurablePeerIds &&
                    operation == null && activeSession == null
            }
            val automaticAndAllowed = synchronized(operationLock) {
                resumeRequested && idHex !in blockedDurablePeerIds &&
                    operation == null && activeSession == null
            }
            if (!manualAndAllowed && !automaticAndAllowed) return@forEach
            val snapshot = synchronized(operationLock) { deviceDirectory?.snapshot() } ?: return@forEach
            if (snapshot.devices.none { it.deviceId == deviceId }) return@forEach
            val localId = snapshot.localDeviceId.copyBytes()
            val (cachedRoute, autoResumeAllowed) = try {
                recoveryMetadata.find(deviceId, localId) to
                    recoveryMetadata.allowsAutomaticResume(deviceId, localId)
            } finally {
                localId.fill(0)
            }
            // mDNS is only a LAN hint. A peer with an authenticated Internet route must keep
            // using that route until a new authenticated session commits a replacement.
            if (cachedRoute?.toRecoveryEndpoint(allowDisabled = true)?.isInternetMode == true) {
                return@forEach
            }
            if (!autoResumeAllowed && !manualAndAllowed) return@forEach
            startDurableReconnect(
                deviceId,
                endpoint,
                manual = manualAndAllowed,
                autoEndpointKey = if (manualAndAllowed) null else autoEndpointKey(idHex, endpoint),
            )
        }
    }

    /** Tries cached authenticated durable routes once per bounded lifecycle episode. */
    private fun startCachedAutomaticResumes() {
        if (closed.get() || instrumentedTestMode || !profileReady) return
        val snapshot = synchronized(operationLock) {
            if (!resumeRequested || operation != null || activeSession != null || durableAttempt != null) return
            deviceDirectory?.snapshot()
        } ?: return
        val localId = snapshot.localDeviceId.copyBytes()
        try {
            for (peer in snapshot.devices) {
                val id = peer.deviceId
                val idHex = deviceIdHex(id)
                val allowed = synchronized(operationLock) {
                    resumeRequested && operation == null && activeSession == null && durableAttempt == null &&
                        idHex !in blockedDurablePeerIds
                }
                if (!allowed || !recoveryMetadata.allowsAutomaticResume(id, localId)) continue
                val route = recoveryMetadata.find(id, localId) ?: continue
                val endpoint = route.toRecoveryEndpoint(allowDisabled = false) ?: continue
                if (endpoint.isInternetMode) {
                    if (!internetAvailable) continue
                    startRecoveryReconnect(
                        id,
                        endpoint,
                        manual = false,
                        autoEndpointKey = autoEndpointKey(idHex, endpoint),
                    )
                } else {
                    if (!hasLanPermission()) continue
                    val lanEndpoint = route.toLanPeerEndpoint(allowDisabled = false) ?: continue
                    val selected = synchronized(operationLock) {
                        // A live mDNS candidate is handled by onDurableEndpointsChanged. Use the
                        // stored route only when discovery has not supplied a current endpoint.
                        if (idHex in durableEndpoints) null else lanEndpoint
                    } ?: continue
                    startDurableReconnect(
                        id,
                        selected,
                        manual = false,
                        autoEndpointKey = autoEndpointKey(idHex, selected),
                    )
                }
            }
        } finally {
            localId.fill(0)
        }
    }

    private fun autoEndpointKey(idHex: String, endpoint: LanPeerEndpoint): String =
        "$idHex|${endpoint.host}|${endpoint.port}"

    private fun autoEndpointKey(idHex: String, endpoint: RecoveryEndpoint): String =
        if (endpoint.isInternetMode) "$idHex|internet|${endpoint.relayOrigin}|${endpoint.roomHex}"
        else "$idHex|${endpoint.host}|${endpoint.port}"

    /** Must be called while holding [operationLock]. */
    private fun markAutoEndpointTriedLocked(key: String): Boolean {
        if (key in autoTriedEndpointKeys) return false
        autoTriedEndpointKeys += key
        while (autoTriedEndpointKeys.size > MAX_AUTO_TRIED_ENDPOINT_KEYS) {
            val oldest = autoTriedEndpointKeys.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
        return true
    }

    private fun startDurableReconnect(
        deviceId: DeviceId,
        endpoint: LanPeerEndpoint,
        manual: Boolean,
        autoEndpointKey: String? = null,
    ): Boolean {
        val idHex = deviceIdHex(deviceId)
        if (endpoint.mode != DURABLE_MODE || endpoint.deviceIdHint != idHex ||
            !DebugLanAddress.isAllowed(endpoint.host) || endpoint.port !in 1..65535
        ) return false
        return startRecoveryReconnect(
            deviceId,
            RecoveryEndpoint(endpoint.host, endpoint.port, durableMode = true),
            manual,
            autoEndpointKey,
        )
    }

    private fun startRecoveryReconnect(
        deviceId: DeviceId,
        endpoint: RecoveryEndpoint,
        manual: Boolean,
        autoEndpointKey: String? = null,
    ): Boolean {
        val idBytes = deviceId.copyBytes()
        val idHex = idBytes.toLowerHex()
        try {
            if (!isValidRecoveryEndpoint(endpoint)) return false

            val attempt: DurableRecoveryAttempt
            synchronized(operationLock) {
                if (closed.get() || instrumentedTestMode || !profileReady || operation != null ||
                    activeSession != null || durableAttempt != null || idHex in blockedDurablePeerIds
                ) return false
                val directory = deviceDirectory ?: return false
                if (directory.snapshot().devices.none { it.deviceId == deviceId }) return false
                if (!manual && autoEndpointKey != null && autoEndpointKey in autoTriedEndpointKeys) return false
                val generation = if (manual) {
                    pendingManualGenerations[idHex] ?: return false
                } else {
                    nextSessionGeneration.incrementAndGet()
                }
                if (generation <= 0L || !directory.beginSession(idBytes, generation)) return false
                if (!manual && autoEndpointKey != null && !markAutoEndpointTriedLocked(autoEndpointKey)) return false
                directory.updateConnectionState(
                    idBytes,
                    generation,
                    DeviceConnectionState(DeviceConnectionStatus.RECONNECTING, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
                attempt = DurableRecoveryAttempt(
                    deviceId = deviceId,
                    endpoint = endpoint,
                    manual = manual,
                    generation = generation,
                )
                durableAttempt = attempt
                pendingManualReconnectIds.remove(idHex)
                pendingManualGenerations.remove(idHex)
                cancelManualReconnectTimeoutLocked(idHex)
            }
            try {
                durableRecoveryWorker.execute { runDurableReconnect(attempt) }
            } catch (_: Exception) {
                synchronized(operationLock) {
                    if (durableAttempt === attempt) durableAttempt = null
                }
                deviceDirectory?.updateConnectionState(
                    idBytes,
                    attempt.generation,
                    DeviceConnectionState(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
                if (manual) postStatus(PairingLabUiStatus.CONNECTION_ERROR)
                return false
            }
            return true
        } finally {
            idBytes.fill(0)
        }
    }

    private fun runDurableReconnect(attempt: DurableRecoveryAttempt) {
        val idBytes = attempt.deviceId.copyBytes()
        val idHex = idBytes.toLowerHex()
        val deadline = System.nanoTime() + RECOVERY_WINDOW_NANOS
        val attemptRandom = SecureRandom()
        var transferred = false
        var fatalReason: DeviceDisconnectReason? = null
        var finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
        var observedSignalRevision = attempt.signalRevisionAtStart
        attempt.thread = Thread.currentThread()
        try {
            for (number in 1..MAX_RECOVERY_ATTEMPTS) {
                if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) {
                    finalReason = DeviceDisconnectReason.CANCELLED
                    break
                }
                val remainingAtStart = deadline - System.nanoTime()
                if (remainingAtStart <= 0L) break
                val beforeBackoff = recoverySignal.snapshot()
                val eventBeforeBackoff = beforeBackoff.revision != observedSignalRevision
                if (eventBeforeBackoff) observedSignalRevision = beforeBackoff.revision
                val endpointBeforeBackoff = attempt.endpoint.get()
                val baseDelay = if (eventBeforeBackoff || (attempt.manual && number == 1)) {
                    0L
                } else {
                    jitteredBackoffMillis(number, attemptRandom)
                }
                val delayNanos = TimeUnit.MILLISECONDS.toNanos(baseDelay)
                val retryAt = System.nanoTime() + delayNanos
                if (number > 1 || baseDelay > 0L) {
                    publishDurableRetryState(attempt, idBytes, number, retryAt, deadline)
                }
                recoveryLog(
                    "durable_backoff",
                    if (eventBeforeBackoff) "network_change" else "scheduled",
                )
                when (attempt.waitUntil(
                    retryAtNanos = retryAt,
                    recoveryDeadlineNanos = deadline,
                    observedRevision = beforeBackoff.revision,
                    requiresInternet = endpointBeforeBackoff.isInternetMode,
                )) {
                    DurableWaitResult.READY -> Unit
                    DurableWaitResult.CANCELLED -> {
                        finalReason = DeviceDisconnectReason.CANCELLED
                        break
                    }
                    DurableWaitResult.TRUST_REVOKED -> {
                        fatalReason = DeviceDisconnectReason.TRUST_REVOKED
                        finalReason = DeviceDisconnectReason.TRUST_REVOKED
                        break
                    }
                    DurableWaitResult.WINDOW_EXPIRED -> break
                }
                if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) {
                    finalReason = DeviceDisconnectReason.CANCELLED
                    break
                }
                if (deadline - System.nanoTime() <= 0L) break

                // Snapshot immediately before creating credentials/transport. Any event while
                // this attempt negotiates remains newer and shortens exactly the next retry.
                observedSignalRevision = recoverySignal.snapshot().revision
                val endpoint = attempt.endpoint.get()
                var identity: LabIdentity? = null
                var transport: DebugWebRtcTransport? = null
                var sessionId: ByteArray? = null
                var pendingEstablished: EstablishedSession? = null
                var transferredThisAttempt = false
                val attemptStartedAt = System.nanoTime()
                val cancellation = PairingLabCancellation()
                attempt.noiseCancellation.set(cancellation)
                try {
                    if (!isValidRecoveryEndpoint(endpoint)) {
                        fatalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                        break
                    }
                    identity = when (val loaded = identityStore.loadExisting(profileId)) {
                        is SecurityResult.Success -> loaded.value
                        is SecurityResult.Failure -> throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                    }
                    val localId = identity.publicIdentity().deviceId()
                    val trust = try {
                        DebugTrustRepository(appContext, profileId, localId).also { it.validateExistingProfile() }
                    } finally {
                        localId.fill(0)
                    }
                    val expectedPeer = trust.lookupTrustedPeer(idBytes)
                        ?: throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                    expectedPeer.validate()
                    if (expectedPeer.deviceId().let { actual ->
                            try { MessageDigest.isEqual(actual, idBytes) } finally { actual.fill(0) }
                        }.not()
                    ) {
                        throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                    }
                    if (!trustMatchesExact(identity, trust, expectedPeer)) {
                        throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                    }
                    if (attempt.isCancelled()) throw PairingLabException(PairingLabErrorCode.CANCELLED)

                    val localDeviceId = identity.publicIdentity().deviceId()
                    try {
                        transport = if (endpoint.isInternetMode) {
                            val roomId = decodeLowerHex(checkNotNull(endpoint.roomHex), INTERNET_ROOM_BYTES)
                                ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                            try {
                                DebugWebRtcTransport.forInternetReconnect(
                                    appContext,
                                    checkNotNull(endpoint.relayOrigin),
                                    roomId,
                                    localDeviceId,
                                )
                            } finally {
                                roomId.fill(0)
                            }
                        } else {
                            DebugWebRtcTransport.forDurableReconnect(
                                appContext,
                                endpoint.host,
                                endpoint.port,
                                localDeviceId,
                            )
                        }
                    } finally {
                        localDeviceId.fill(0)
                    }
                    attempt.transport.set(transport)
                    if (deadline - System.nanoTime() <= 0L) break
                    if (endpoint.isInternetMode) {
                        prepareInternetIce(transport, checkNotNull(identity)) {
                            attempt.isCancelled() || closed.get() || operationIsBusyForDurable()
                        }
                    }
                    val remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (remainingMillis <= 0L) break
                    transport.connect(minOf(remainingMillis, MAX_RESUME_CONNECT_MILLIS))
                    sessionId = transport.copyNegotiatedSessionId()
                    if (attempt.isCancelled() || operationIsBusyForDurable()) {
                        throw PairingLabException(PairingLabErrorCode.CANCELLED)
                    }
                    val clientTimeout = minOf(
                        SESSION_TIMEOUT_MS,
                        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L),
                    )
                    pendingEstablished = PairingLabClient(identity).reconnect(
                        expectedPeer = expectedPeer,
                        sessionId = sessionId,
                        transport = transport,
                        trust = trust,
                        cancellation = cancellation,
                        timeoutMillis = clientTimeout,
                    )
                    ensurePersistedTrustMatches(trust, pendingEstablished.peer)
                    if (attempt.isCancelled() || operationIsBusyForDurable()) {
                        throw PairingLabException(PairingLabErrorCode.CANCELLED)
                    }
                    if (!installSession(
                            op = null,
                            session = pendingEstablished,
                            trust = trust,
                            recoveryHost = endpoint.host.takeUnless { endpoint.isInternetMode },
                            authenticatedEndpoint = endpoint,
                            recoveryGeneration = attempt.generation,
                            recoveryAttempt = attempt,
                        )
                    ) {
                        throw PairingLabException(PairingLabErrorCode.CANCELLED)
                    }
                    transferred = true
                    transferredThisAttempt = true
                    pendingEstablished = null
                    return
                } catch (error: PairingLabTransportException) {
                    when (error.error) {
                        PairingLabTransportError.CANCELLED -> {
                            finalReason = DeviceDisconnectReason.CANCELLED
                            if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) break
                        }
                        else -> finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                    }
                } catch (error: PairingLabException) {
                    when (error.code) {
                        PairingLabErrorCode.IDENTITY_MISMATCH,
                        PairingLabErrorCode.TRUST_FAILURE -> {
                            fatalReason = DeviceDisconnectReason.TRUST_REVOKED
                            finalReason = DeviceDisconnectReason.TRUST_REVOKED
                        }
                        PairingLabErrorCode.PROTOCOL,
                        PairingLabErrorCode.CRYPTO,
                        PairingLabErrorCode.REMOTE_ABORTED -> {
                            fatalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                            finalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                        }
                        PairingLabErrorCode.CANCELLED,
                        PairingLabErrorCode.CLOSED -> finalReason = DeviceDisconnectReason.CANCELLED
                        else -> finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                    }
                    if (fatalReason != null || finalReason == DeviceDisconnectReason.CANCELLED) break
                } catch (_: DebugTrustStoreException) {
                    fatalReason = DeviceDisconnectReason.TRUST_REVOKED
                    finalReason = DeviceDisconnectReason.TRUST_REVOKED
                    break
                } catch (_: Exception) {
                    finalReason = if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) {
                        DeviceDisconnectReason.CANCELLED
                    } else {
                        DeviceDisconnectReason.TRANSPORT_ERROR
                    }
                    if (finalReason == DeviceDisconnectReason.CANCELLED) break
                } finally {
                    recoveryLog(
                        "durable_attempt",
                        when {
                            transferredThisAttempt -> "connected"
                            fatalReason != null -> "stopped"
                            attempt.isCancelled() || closed.get() || operationIsBusyForDurable() -> "cancelled"
                            else -> "retry"
                        },
                        System.nanoTime() - attemptStartedAt,
                    )
                    pendingEstablished?.close()
                    identity?.close()
                    sessionId?.fill(0)
                    attempt.transport.compareAndSet(transport, null)
                    attempt.noiseCancellation.compareAndSet(cancellation, null)
                    if (!transferredThisAttempt) {
                        runCatching { transport?.cancel() }
                        runCatching { transport?.close() }
                    }
                }
                if (number == MAX_RECOVERY_ATTEMPTS || deadline - System.nanoTime() <= 0L) break
            }
        } finally {
            attempt.thread = null
            if (!transferred) {
                deviceDirectory?.updateConnectionState(
                    idBytes,
                    attempt.generation,
                    DeviceConnectionState(
                        if (finalReason == DeviceDisconnectReason.CANCELLED && fatalReason == null) {
                            DeviceConnectionStatus.DISCONNECTED
                        } else {
                            DeviceConnectionStatus.FAILURE
                        },
                        fatalReason ?: finalReason,
                    ),
                )
            }
            synchronized(operationLock) {
                if (durableAttempt === attempt) durableAttempt = null
                if (fatalReason != null) blockedDurablePeerIds += idHex
                if (attempt.manual) pendingManualReconnectIds.remove(idHex)
            }
            if (fatalReason != null) postStatus(PairingLabUiStatus.TRUST_ERROR)
            else if (attempt.manual && !transferred && !attempt.isCancelled() &&
                !closed.get() && !operationIsBusyForDurable()
            ) {
                postStatus(PairingLabUiStatus.CONNECTION_ERROR)
            }
            if (!transferred && !closed.get() && !operationIsBusyForDurable()) maybeStartAnotherAutoResume()
            idBytes.fill(0)
        }
    }

    private fun trustMatchesExact(
        identity: LabIdentity,
        trust: DebugTrustRepository,
        expectedPeer: LabPublicIdentity,
    ): Boolean {
        val localId = identity.publicIdentity().deviceId()
        return try {
            trust.localDeviceId().let { persistedLocalId ->
                try { MessageDigest.isEqual(localId, persistedLocalId) } finally { persistedLocalId.fill(0) }
            } && runCatching {
                expectedPeer.validate()
                val peerId = expectedPeer.deviceId()
                try { trust.lookupTrustedPeer(peerId)?.let { samePublicIdentity(expectedPeer, it) } == true }
                finally { peerId.fill(0) }
            }.getOrDefault(false)
        } finally {
            localId.fill(0)
        }
    }

    private fun durableTrustStillValid(deviceId: ByteArray): Boolean {
        var identity: LabIdentity? = null
        return try {
            identity = when (val loaded = identityStore.loadExisting(profileId)) {
                is SecurityResult.Success -> loaded.value
                is SecurityResult.Failure -> return false
            }
            val localId = checkNotNull(identity).publicIdentity().deviceId()
            try {
                val trust = DebugTrustRepository(appContext, profileId, localId).also {
                    it.validateExistingProfile()
                }
                val expectedPeer = trust.lookupTrustedPeer(deviceId) ?: return false
                expectedPeer.validate()
                val peerId = expectedPeer.deviceId()
                try {
                    MessageDigest.isEqual(peerId, deviceId) &&
                        trustMatchesExact(checkNotNull(identity), trust, expectedPeer)
                } finally {
                    peerId.fill(0)
                }
            } finally {
                localId.fill(0)
            }
        } catch (_: Exception) {
            false
        } finally {
            identity?.close()
        }
    }

    private fun publishDurableRetryState(
        attempt: DurableRecoveryAttempt,
        idBytes: ByteArray,
        number: Int,
        retryAtNanos: Long,
        deadlineNanos: Long,
    ) {
        val nowNanos = System.nanoTime()
        val nowMillis = System.currentTimeMillis()
        val delayMillis = TimeUnit.NANOSECONDS.toMillis((retryAtNanos - nowNanos).coerceAtLeast(0L))
        val deadlineMillis = TimeUnit.NANOSECONDS.toMillis((deadlineNanos - nowNanos).coerceAtLeast(0L))
        deviceDirectory?.updateConnectionState(
            idBytes,
            attempt.generation,
            DeviceConnectionState(
                status = DeviceConnectionStatus.RECONNECTING,
                reason = DeviceDisconnectReason.TRANSPORT_ERROR,
                recovery = DeviceRecoveryInfo(
                    attempt = number.coerceIn(1, MAX_RECOVERY_ATTEMPTS),
                    maxAttempts = MAX_RECOVERY_ATTEMPTS,
                    nextAttemptAtEpochMillis = nowMillis + delayMillis,
                    deadlineEpochMillis = nowMillis + deadlineMillis,
                    triggerReason = DeviceDisconnectReason.TRANSPORT_ERROR,
                ),
            ),
        )
    }

    private fun maybeStartAnotherAutoResume() {
        if (!resumeRequested || closed.get() || !profileReady) return
        val endpoints = synchronized(operationLock) { durableEndpoints.values.toList() }
        onDurableEndpointsChanged(endpoints)
        startCachedAutomaticResumes()
    }

    private fun operationIsBusyForDurable(): Boolean = synchronized(operationLock) { operation != null }

    private fun jitteredBackoffMillis(attempt: Int, random: SecureRandom): Long {
        val base = RECOVERY_BACKOFF_MILLIS[attempt - 1]
        val range = (base / 5L).toInt()
        val jitter = if (range == 0) 0 else random.nextInt(range * 2 + 1) - range
        return (base + jitter).coerceAtLeast(1L)
    }

    private fun awaitDurableRecoveryDrain(op: Operation) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(MAX_DURABLE_DRAIN_SECONDS)
        while (synchronized(operationLock) { durableAttempt != null }) {
            requireActive(op)
            if (System.nanoTime() - deadline >= 0L) throw PairingLabException(PairingLabErrorCode.TIMEOUT)
            try {
                Thread.sleep(DRAIN_POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw PairingLabException(PairingLabErrorCode.CANCELLED)
            }
        }
    }

    private fun cancelActiveDurableAttempt(disableIntent: Boolean, deviceId: DeviceId? = null): Boolean {
        val current = synchronized(operationLock) {
            durableAttempt?.takeIf { deviceId == null || it.deviceId == deviceId }
        }
        current?.cancel()
        if (disableIntent && deviceId != null) {
            val disabled = disableRecoveryIntent(deviceId)
            if (!disabled) postStatus(PairingLabUiStatus.TRUST_ERROR)
            return current != null || !disabled
        }
        return current != null
    }

    private fun disableRecoveryIntent(deviceId: DeviceId): Boolean {
        val localId = synchronized(operationLock) { deviceDirectory?.snapshot()?.localDeviceId?.copyBytes() }
            ?: return false
        return try {
            recoveryMetadata.disable(deviceId, localId)
        } finally {
            localId.fill(0)
        }
    }

    private fun hasLanPermission(): Boolean {
        val permission = when {
            android.os.Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
            android.os.Build.VERSION.SDK_INT == 36 -> "android.permission.NEARBY_WIFI_DEVICES"
            else -> null
        } ?: return true
        return try {
            appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    private fun deviceIdHex(deviceId: DeviceId): String {
        val bytes = deviceId.copyBytes()
        return try { bytes.toLowerHex() } finally { bytes.fill(0) }
    }

    private fun DebugRecoveryRoute.toRecoveryEndpoint(allowDisabled: Boolean): RecoveryEndpoint? {
        if (!enabled && !allowDisabled) return null
        if (relayOrigin != null || roomHex != null) {
            val relay = relayOrigin ?: return null
            val room = roomHex ?: return null
            return RecoveryEndpoint(
                host = "",
                port = 0,
                relayOrigin = relay,
                roomHex = room,
            ).takeIf(::isValidRecoveryEndpoint)
        }
        return if (durableMode && DebugLanAddress.isAllowed(host) && port in 1..65535) {
            RecoveryEndpoint(host, port, durableMode = true)
        } else null
    }

    private fun DebugRecoveryRoute.toLanPeerEndpoint(allowDisabled: Boolean): LanPeerEndpoint? =
        toRecoveryEndpoint(allowDisabled)?.takeUnless { it.isInternetMode }?.let { endpoint ->
            LanPeerEndpoint(
                serviceName = CACHED_RECOVERY_SERVICE_NAME,
                host = endpoint.host,
                port = endpoint.port,
                mode = DURABLE_MODE,
                deviceIdHint = remoteDeviceIdHex,
            )
        }

    private fun isValidRecoveryEndpoint(endpoint: RecoveryEndpoint): Boolean =
        if (endpoint.isInternetMode) {
            endpoint.host.isEmpty() && endpoint.port == 0 && !endpoint.durableMode &&
                endpoint.relayOrigin?.let(DebugInternetTransportConfig::isValidRelayOrigin) == true &&
                endpoint.roomHex?.matches(INTERNET_ROOM_ID) == true && endpoint.roomHex.any { it != '0' }
        } else {
            endpoint.relayOrigin == null && endpoint.roomHex == null && endpoint.durableMode &&
                DebugLanAddress.isAllowed(endpoint.host) && endpoint.port in 1..65535
        }

    private fun decodeLowerHex(value: String, expectedBytes: Int): ByteArray? {
        if (value.length != expectedBytes * 2 || !LOWER_HEX_PATTERN.matches(value)) return null
        return ByteArray(expectedBytes) { index ->
            val high = value[index * 2].digitToIntOrNull(16) ?: return null
            val low = value[index * 2 + 1].digitToIntOrNull(16) ?: return null
            ((high shl 4) or low).toByte()
        }
    }

    private fun parseDeviceIdHex(value: String): DeviceId? {
        if (!Regex("[0-9a-f]{64}").matches(value) || value.all { it == '0' }) return null
        val bytes = ByteArray(32) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return try { DeviceId(bytes) } catch (_: Exception) { null } finally { bytes.fill(0) }
    }

    private fun ByteArray.toLowerHex(): String = joinToString(separator = "") { byte ->
        val value = byte.toInt() and 0xff
        "${LOWER_HEX[value ushr 4]}${LOWER_HEX[value and 0x0f]}"
    }

    /** Subscribes before or after profile loading; null means the profile snapshot is not ready yet. */
    fun observeDevices(observer: (DeviceSnapshot?) -> Unit): DeviceSubscription {
        val id: Long
        val slot = DeviceObserverSlot(observer)
        val initial = synchronized(operationLock) {
            id = nextDeviceObserverId++
            deviceObservers[id] = slot
            deviceDirectory?.snapshot()
        }
        slot.deliver(initial)
        return DeviceSubscription {
            if (slot.dispose()) synchronized(operationLock) { deviceObservers.remove(id) }
        }
    }

    /** Returns the current sustained-session handle for a future framework-owned control surface. */
    fun sessionHandle(): SessionHandle? = synchronized(operationLock) { activeSession?.handle }

    fun connectionInfo(deviceId: DeviceId): org.kryptopass.pairinglab.LabConnectionInfo? {
        val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } } ?: return null
        return runtime.connectionInfo()
    }


    /** Disconnects the current authenticated session only when it belongs to [deviceId]. */
    fun disconnectDevice(deviceId: DeviceId): Boolean {
        if (instrumentedTestMode || !isAuthorizedPeer(deviceId)) return false
        val runtime: SessionRuntime?
        val attempt: DurableRecoveryAttempt?
        val pendingGeneration: Long?
        val idHex = deviceIdHex(deviceId)
        synchronized(operationLock) {
            runtime = activeSession?.takeIf { it.deviceId == deviceId }
            attempt = durableAttempt?.takeIf { it.deviceId == deviceId }
            blockedDurablePeerIds += idHex
            runtime?.markHumanStopPending()
            pendingManualReconnectIds.remove(idHex)
            pendingGeneration = pendingManualGenerations.remove(idHex)
            cancelManualReconnectTimeoutLocked(idHex)
        }
        // Block installation under operationLock first; a racing authenticated actor either is
        // already the runtime below or cannot become current after this human stop.
        attempt?.cancel()
        val persisted = runtime?.requestDisconnect(SessionCloseReason.USER_REQUESTED)
            ?: disableRecoveryIntent(deviceId)
        if (!persisted) {
            synchronized(operationLock) { blockedDurablePeerIds += idHex }
            postStatus(PairingLabUiStatus.TRUST_ERROR)
        }
        if (pendingGeneration != null) {
            val idBytes = deviceId.copyBytes()
            try {
                deviceDirectory?.updateConnectionState(
                    idBytes,
                    pendingGeneration,
                    DeviceConnectionState(DeviceConnectionStatus.DISCONNECTED, DeviceDisconnectReason.USER_REQUESTED),
                )
            } finally {
                idBytes.fill(0)
            }
        }
        return persisted
    }

    private fun isAuthorizedPeer(deviceId: DeviceId): Boolean = synchronized(operationLock) {
        deviceDirectory?.snapshot()?.devices?.any { it.deviceId == deviceId } == true
    }

    fun refreshProfileState() {
        if (synchronized(operationLock) { activeSession != null }) return
        val op = beginBusyOperation(profileLoad = true) ?: return
        profileAbsent = false
        postOperationStatus(op, PairingLabUiStatus.LOADING_PROFILE)
        worker.execute {
            try {
                val status = when (val result = identityStore.profileState(profileId)) {
                    is SecurityResult.Failure -> PairingLabUiStatus.PROFILE_ERROR
                    is SecurityResult.Success -> when (result.value) {
                        DebugProfileState.ABSENT -> { profileAbsent = true; PairingLabUiStatus.NO_PROFILE }
                        DebugProfileState.EXISTS -> when (val loaded = identityStore.loadExisting(profileId)) {
                            is SecurityResult.Success -> {
                                try {
                                    prepareTrust(loaded.value)
                                } finally {
                                    loaded.value.close()
                                }
                            }
                            is SecurityResult.Failure -> PairingLabUiStatus.PROFILE_ERROR
                        }
                    }
                }
                profileReady = status == PairingLabUiStatus.PROFILE_READY
                if (!profileReady) synchronized(operationLock) { resumeRequested = false }
                finishOperation(op, status)
            } catch (_: Exception) {
                profileReady = false
                synchronized(operationLock) { resumeRequested = false }
                finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
            } finally {
                clearOperation(op)
            }
        }
    }

    /** Legacy explicit setup; first pairing can also prepare a genuinely absent identity. */
    fun createProfile() {
        val op = beginBusyOperation() ?: return
        profileAbsent = false
        postOperationStatus(op, PairingLabUiStatus.LOADING_PROFILE)
        worker.execute {
            var identity: LabIdentity? = null
            try {
                val result = try {
                    identity = LabIdentity.generate()
                    identityStore.createNew(profileId, checkNotNull(identity))
                } catch (_: Exception) {
                    SecurityResult.Failure(org.kryptopass.android.security.SecurityError.CRYPTO_FAILURE)
                }
                when (result) {
                    is SecurityResult.Success -> {
                        val status = prepareTrust(checkNotNull(identity), createTrustIfAbsent = true)
                        profileReady = status == PairingLabUiStatus.PROFILE_READY
                        finishOperation(op, status)
                    }
                    is SecurityResult.Failure -> {
                        profileReady = false
                        finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                    }
                }
            } finally {
                identity?.close()
                clearOperation(op)
            }
        }
    }

    /** Loads and validates an existing emulator profile; it never creates or replaces it. */
    fun loadProfile() {
        val op = beginBusyOperation() ?: return
        profileAbsent = false
        postOperationStatus(op, PairingLabUiStatus.LOADING_PROFILE)
        worker.execute {
            try {
                val result = identityStore.loadExisting(profileId)
                if (result is SecurityResult.Success) {
                    val status = try {
                        prepareTrust(result.value)
                    } finally {
                        result.value.close()
                    }
                    profileReady = status == PairingLabUiStatus.PROFILE_READY
                    finishOperation(op, status)
                } else {
                    profileReady = false
                    finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                }
            } finally {
                clearOperation(op)
            }
        }
    }

    /** Parses, connects, and runs one pairing or reconnect session on a worker thread. */
    fun connect(code: String, reconnect: Boolean?, manualHost: String = "", expectedDeviceId: DeviceId? = null) {
        val op = beginBusyOperation() ?: return
        cancelActiveDurableAttempt(disableIntent = false)
        postOperationStatus(op, PairingLabUiStatus.CONNECTING)
        worker.execute {
            var bootstrap: DebugPairingBootstrap? = null
            var transport: DebugConnectableTransport? = null
            var identity: LabIdentity? = null
            var pendingEstablishedSession: EstablishedSession? = null
            var sessionTransferred = false
            try {
                awaitDurableRecoveryDrain(op)
                requireActive(op)
                when (val parsed = DebugPairingBootstrapParser.parse(code)) {
                    is BootstrapParseResult.Failure -> {
                        finishOperation(op, when (parsed.reason) {
                            BootstrapFailure.EXPIRED -> PairingLabUiStatus.EXPIRED
                            BootstrapFailure.MALFORMED -> PairingLabUiStatus.INVALID_CODE
                        })
                        return@execute
                    }
                    is BootstrapParseResult.Success -> bootstrap = parsed.value
                }
                val parsedBootstrap = checkNotNull(bootstrap)
                if (reconnect != null && reconnect != (parsedBootstrap is DebugPairingBootstrap.Reconnect)) {
                    finishOperation(op, PairingLabUiStatus.INVALID_CODE)
                    return@execute
                }
                if (expectedDeviceId != null) {
                    val actual = (parsedBootstrap as? DebugPairingBootstrap.Reconnect)?.copyExpectedDeviceId()
                    val expected = expectedDeviceId.copyBytes()
                    val matches = try { actual != null && MessageDigest.isEqual(actual, expected) }
                        finally { actual?.fill(0); expected.fill(0) }
                    if (!matches) {
                        finishOperation(op, PairingLabUiStatus.WRONG_DEVICE)
                        return@execute
                    }
                }
                val internetCarrier = parsedBootstrap.carrier == DebugPairingCarrier.INTERNET_WEBRTC
                val host = if (internetCarrier) "" else manualHost.trim().ifEmpty { parsedBootstrap.host }
                if (manualHost.isNotBlank() && parsedBootstrap.carrier != DebugPairingCarrier.LAN_WEBRTC) {
                    finishOperation(op, PairingLabUiStatus.FAILED)
                    return@execute
                }
                if (parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC && !DebugLanAddress.isAllowed(host)) {
                    finishOperation(op, PairingLabUiStatus.FAILED)
                    return@execute
                }
                profileReady = false
                val profileState = when (val state = identityStore.profileState(profileId)) {
                    is SecurityResult.Success -> state.value
                    is SecurityResult.Failure -> {
                        profileAbsent = false
                        finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                        return@execute
                    }
                }
                when (profileState) {
                    DebugProfileState.ABSENT -> {
                        profileAbsent = true
                        if (parsedBootstrap !is DebugPairingBootstrap.Pairing) {
                            finishOperation(op, PairingLabUiStatus.NEEDS_PAIRING)
                            return@execute
                        }
                        DebugTrustRepository.validateNewProfileCreation(appContext, profileId)
                        requireActive(op)
                        identity = LabIdentity.generate()
                        when (identityStore.createNew(profileId, checkNotNull(identity))) {
                            is SecurityResult.Success -> Unit
                            is SecurityResult.Failure -> {
                                profileAbsent = false
                                finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                                return@execute
                            }
                        }
                    }
                    DebugProfileState.EXISTS -> {
                        profileAbsent = false
                        identity = when (val loaded = identityStore.loadExisting(profileId)) {
                            is SecurityResult.Success -> loaded.value
                            is SecurityResult.Failure -> {
                                finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                                return@execute
                            }
                        }
                    }
                }
                val localDeviceId = checkNotNull(identity).publicIdentity().deviceId()
                val trust = try {
                    DebugTrustRepository(appContext, profileId, localDeviceId)
                } finally {
                    localDeviceId.fill(0)
                }
                if (profileState == DebugProfileState.ABSENT) {
                    trust.prepare()
                } else {
                    trust.validateExistingProfile()
                }
                refreshDeviceDirectory(trust)
                profileReady = true
                profileAbsent = false
                // Cancellation may arrive while the first profile is created; do not start I/O after it.
                requireActive(op)
                if (parsedBootstrap is DebugPairingBootstrap.Reconnect) {
                    val expectedId = parsedBootstrap.copyExpectedDeviceId()
                    val known = try { trust.lookupTrustedPeer(expectedId) != null } finally { expectedId.fill(0) }
                    if (!known) {
                        finishOperation(op, PairingLabUiStatus.NEEDS_PAIRING)
                        return@execute
                    }
                }
                val cancellation = op.cancellation
                requireActive(op)
                transport = when (parsedBootstrap.carrier) {
                    DebugPairingCarrier.LOOPBACK_TCP -> DebugTcpFrameTransport(parsedBootstrap.port)
                    DebugPairingCarrier.LAN_WEBRTC -> {
                        val transportSession = parsedBootstrap.copySessionId()
                        try {
                            DebugWebRtcTransport(appContext, host, parsedBootstrap.port, transportSession)
                        } finally {
                            transportSession.fill(0)
                        }
                    }
                    DebugPairingCarrier.INTERNET_WEBRTC -> {
                        val transportSession = parsedBootstrap.copySessionId()
                        val roomId = parsedBootstrap.copyRoomId()
                            ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                        val localId = checkNotNull(identity).publicIdentity().deviceId()
                        try {
                            DebugWebRtcTransport.forInternetPairing(
                                appContext,
                                checkNotNull(parsedBootstrap.relayOrigin),
                                roomId,
                                transportSession,
                                localId,
                            )
                        } finally {
                            transportSession.fill(0)
                            roomId.fill(0)
                            localId.fill(0)
                        }
                    }
                }
                synchronized(operationLock) {
                    requireActive(op)
                    op.transport = transport
                }
                requireActive(op)
                if (internetCarrier) {
                    val internetTransport = transport as? DebugWebRtcTransport
                        ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                    prepareInternetIce(internetTransport, checkNotNull(identity)) {
                        closed.get() || op.finished.get() || cancellation.isCancelled
                    }
                }
                requireActive(op)
                transport.connect()
                val client = PairingLabClient(identity)
                val listener = PairingLabListener { state ->
                    onState(op, state)
                }
                val sessionId = parsedBootstrap.copySessionId()
                try {
                    val session = when (parsedBootstrap) {
                        is DebugPairingBootstrap.Pairing -> {
                            val localApproval = LocalApproval {
                                val future = CompletableFuture<LocalDecision>()
                                synchronized(operationLock) {
                                    requireActive(op)
                                    op.pendingApproval = future
                                    val response = ui.requestSasApproval(it).toCompletableFuture()
                                    op.uiApproval = response
                                    response.whenComplete { decision, error ->
                                        if (error != null) future.complete(LocalDecision.REJECT)
                                        else future.complete(decision ?: LocalDecision.REJECT)
                                    }
                                }
                                future
                            }
                            client.pair(
                                invitation = parsedBootstrap.invitation,
                                sessionId = sessionId,
                                transport = transport,
                                trust = trust,
                                approval = localApproval,
                                cancellation = cancellation,
                                timeoutMillis = SESSION_TIMEOUT_MS,
                                listener = listener,
                            )
                        }
                        is DebugPairingBootstrap.Reconnect -> {
                            val expectedId = parsedBootstrap.copyExpectedDeviceId()
                            try {
                                val expected = trust.lookupTrustedPeer(expectedId)
                                    ?: throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                                client.reconnect(
                                    expectedPeer = expected,
                                    sessionId = sessionId,
                                    transport = transport,
                                    trust = trust,
                                    cancellation = cancellation,
                                    timeoutMillis = SESSION_TIMEOUT_MS,
                                    listener = listener,
                                )
                            } finally {
                                expectedId.fill(0)
                            }
                        }
                    }
                    pendingEstablishedSession = session
                    ensurePersistedTrustMatches(trust, session.peer)
                    val authenticatedEndpoint = if (internetCarrier) {
                        val roomId = parsedBootstrap.copyRoomId()
                            ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                        try {
                            RecoveryEndpoint(
                                host = "",
                                port = 0,
                                relayOrigin = checkNotNull(parsedBootstrap.relayOrigin),
                                roomHex = roomId.toLowerHex(),
                            )
                        } finally {
                            roomId.fill(0)
                        }
                    } else null
                    if (!installSession(
                            op,
                            session,
                            trust,
                            host.takeIf { parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC },
                            authenticatedEndpoint = authenticatedEndpoint,
                        )
                    ) {
                        session.close()
                        pendingEstablishedSession = null
                        finishOperation(op, PairingLabUiStatus.CANCELLED)
                        return@execute
                    }
                    sessionTransferred = true
                    pendingEstablishedSession = null // the session actor now owns it
                    finishOperation(op, if (parsedBootstrap is DebugPairingBootstrap.Reconnect) PairingLabUiStatus.RECONNECTED else PairingLabUiStatus.TRUSTED)
                } finally {
                    sessionId.fill(0)
                }
            } catch (error: PairingLabTransportException) {
                finishOperation(op, when (error.error) {
                    PairingLabTransportError.CANCELLED -> PairingLabUiStatus.CANCELLED
                    PairingLabTransportError.TIMEOUT -> PairingLabUiStatus.TIMED_OUT
                    else -> PairingLabUiStatus.CONNECTION_ERROR
                })
            } catch (error: PairingLabException) {
                finishOperation(op, statusFor(error.code))
            } catch (_: DebugTrustStoreException) {
                profileReady = false
                finishOperation(op, PairingLabUiStatus.TRUST_ERROR)
            } catch (_: Exception) {
                finishOperation(op, PairingLabUiStatus.FAILED)
            } finally {
                op.pendingApproval?.complete(LocalDecision.CANCEL)
                op.uiApproval?.complete(LocalDecision.CANCEL)
                identity?.close()
                bootstrap?.close()
                pendingEstablishedSession?.close()
                if (op.transport != null) {
                    op.transport?.close()
                    op.transport = null
                } else if (!sessionTransferred) {
                    transport?.close()
                }
                clearOperation(op)
            }
        }
    }

    /** Runs a user-confirmed local deletion only after the current session has stopped. */
    fun forgetDevice(deviceId: DeviceId) = maintainProfile(deviceId)
    fun resetProfile() = maintainProfile(null)

    private fun maintainProfile(forget: DeviceId?) {
        val op = beginBusyOperation() ?: return
        op.maintenance = true
        postOperationStatus(op, PairingLabUiStatus.MAINTENANCE)
        val runtime = synchronized(operationLock) { activeSession }
        val attemptToCancel: DurableRecoveryAttempt?
        val forgetHex = forget?.let(::deviceIdHex)
        synchronized(operationLock) {
            attemptToCancel = durableAttempt?.takeIf { forgetHex == null || deviceIdHex(it.deviceId) == forgetHex }
            if (forgetHex == null) {
                resumeRequested = false
                internetAvailable = false
                internetNetworkMonitor?.close()
                internetNetworkMonitor = null
                durableDiscovery?.close()
                durableDiscovery = null
                durableEndpoints.clear()
                pendingManualReconnectIds.clear()
                pendingManualGenerations.clear()
                manualReconnectTimeouts.keys.toList().forEach(::cancelManualReconnectTimeoutLocked)
            } else {
                durableEndpoints.remove(forgetHex)
                pendingManualReconnectIds.remove(forgetHex)
                pendingManualGenerations.remove(forgetHex)
                cancelManualReconnectTimeoutLocked(forgetHex)
            }
        }
        attemptToCancel?.cancel()
        runtime?.requestDisconnect(SessionCloseReason.USER_REQUESTED)
        worker.execute {
            var identity: LabIdentity? = null
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (runtime != null && !runtime.isCompleted()) {
                    requireActive(op)
                    if (System.nanoTime() >= deadline) throw DebugTrustStoreException()
                    Thread.sleep(25)
                }
                awaitDurableRecoveryDrain(op)
                requireActive(op)
                if (forget == null) {
                    if (identityStore.validateDebugProfileReset(profileId) is SecurityResult.Failure) throw DebugTrustStoreException()
                    DebugTrustRepository.validateDebugProfileReset(appContext, profileId)
                    if (!instrumentedTestMode && !recoveryMetadata.clear()) throw DebugTrustStoreException()
                    profileReady = false
                    profileAbsent = false
                    if (identityStore.resetDebugProfile(profileId) is SecurityResult.Failure) throw DebugTrustStoreException()
                    DebugTrustRepository.resetDebugProfile(appContext, profileId)
                    if (!appContext.getSharedPreferences("kp_device_aliases", Context.MODE_PRIVATE).edit().clear().commit()) throw DebugTrustStoreException()
                    synchronized(operationLock) {
                        deviceDirectorySubscription?.close()
                        deviceDirectorySubscription = null
                        deviceDirectory = null
                    }
                    val observers = synchronized(operationLock) { deviceObservers.values.toList() }
                    observers.forEach { it.deliver(null) }
                    profileAbsent = true
                    finishOperation(op, PairingLabUiStatus.NO_PROFILE)
                } else {
                    identity = when (val loaded = identityStore.loadExisting(profileId)) {
                        is SecurityResult.Success -> loaded.value
                        is SecurityResult.Failure -> throw DebugTrustStoreException()
                    }
                    val localId = checkNotNull(identity).publicIdentity().deviceId()
                    val trust = try { DebugTrustRepository(appContext, profileId, localId) } finally { localId.fill(0) }
                    val id = forget.copyBytes()
                    try {
                        if (!instrumentedTestMode && !recoveryMetadata.remove(forget)) throw DebugTrustStoreException()
                        val aliasKey = id.joinToString("") { "%02X".format(it) }
                        if (!appContext.getSharedPreferences("kp_device_aliases", Context.MODE_PRIVATE).edit().remove(aliasKey).commit()) throw DebugTrustStoreException()
                        trust.forgetAuthorizedPeer(id)
                    } finally { id.fill(0) }
                    refreshDeviceDirectory(trust)
                    finishOperation(op, PairingLabUiStatus.PROFILE_READY)
                }
            } catch (_: Exception) {
                finishOperation(op, PairingLabUiStatus.TRUST_ERROR)
            } finally {
                identity?.close()
                clearOperation(op)
            }
        }
    }

    fun cancel() {
        val state = synchronized(operationLock) {
            Triple(operation, durableAttempt, pendingManualReconnectIds.firstOrNull())
        }
        if (state.first?.maintenance == true) return
        if (state.first == null) {
            val targetHex = state.second?.let { deviceIdHex(it.deviceId) } ?: state.third
            val target = targetHex?.let(::parseDeviceIdHex)
            if (target != null) {
                disconnectDevice(target)
            }
            // Cancelling an empty QR form must not close an unrelated active peer session.
            return
        }
        stop(PairingLabUiStatus.CANCELLED, SessionCloseReason.USER_REQUESTED)
    }

    fun disconnect() {
        if (synchronized(operationLock) { operation?.maintenance == true }) return
        stop(PairingLabUiStatus.CLOSED, SessionCloseReason.USER_REQUESTED)
    }

    private fun stop(finalStatus: PairingLabUiStatus, sessionReason: SessionCloseReason) {
        val (op, runtime, recovery) = synchronized(operationLock) {
            val current = operation
            // A QR attempt may coexist with an older active peer until replacement succeeds.
            // Cancelling that attempt only stops its own operation.
            val runtime = activeSession.takeIf { current == null }
            val recovery = durableAttempt
            if (current != null) {
                current.finished.set(true)
                current.terminalStatus = finalStatus
                postStatus(PairingLabUiStatus.CLOSING)
            } else {
                postStatus(finalStatus)
            }
            Triple(current, runtime, recovery)
        }
        op?.cancellation?.cancel()
        op?.pendingApproval?.complete(LocalDecision.CANCEL)
        op?.uiApproval?.complete(LocalDecision.CANCEL)
        op?.transport?.cancel()
        recovery?.cancel()
        runtime?.requestDisconnect(sessionReason)
    }

    /** Obtains local TURN ICE settings before an Internet carrier starts gathering candidates. */
    private fun prepareInternetIce(
        transport: DebugWebRtcTransport,
        identity: LabIdentity,
        isCancelled: () -> Boolean,
    ) {
        if (isCancelled()) throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
        when (val loaded = DebugTurnBrokerConfig.load(appContext)) {
            DebugTurnBrokerConfig.LoadResult.Missing -> return
            DebugTurnBrokerConfig.LoadResult.Invalid ->
                throw transport.reportInternetTurnFailure(configurationInvalid = true, relayOnly = false)
            is DebugTurnBrokerConfig.LoadResult.Valid -> {
                val result = DebugTurnCredentialClient.fetch(
                    settings = loaded.settings,
                    identity = identity,
                    isCancelled = isCancelled,
                    onCall = transport::registerTurnBrokerCall,
                )
                when (result) {
                    is DebugTurnCredentialClient.FetchResult.Available -> transport.setInternetIce(result.bundle)
                    DebugTurnCredentialClient.FetchResult.Cancelled ->
                        throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                    DebugTurnCredentialClient.FetchResult.Unavailable -> {
                        if (loaded.settings.relayOnly) {
                            throw transport.reportInternetTurnFailure(configurationInvalid = false, relayOnly = true)
                        }
                        transport.setInternetIce(DebugInternetIceBundle.unavailable())
                    }
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop(PairingLabUiStatus.CLOSED, SessionCloseReason.APP_CLOSING)
        synchronized(operationLock) {
            internetNetworkMonitor?.close()
            internetNetworkMonitor = null
            internetAvailable = false
            durableDiscovery?.close()
            durableDiscovery = null
            manualReconnectTimeouts.keys.toList().forEach(::cancelManualReconnectTimeoutLocked)
            pendingManualReconnectIds.clear()
            pendingManualGenerations.clear()
        }
        worker.shutdownNow()
        sessionWorker.shutdown()
        durableRecoveryWorker.shutdownNow()
    }

    private fun prepareTrust(
        identity: LabIdentity,
        createTrustIfAbsent: Boolean = false,
    ): PairingLabUiStatus = try {
        val trust = trustRepository(identity)
        if (createTrustIfAbsent) trust.prepare() else trust.validateExistingProfile()
        refreshDeviceDirectory(trust)
        PairingLabUiStatus.PROFILE_READY
    } catch (_: DebugTrustStoreException) {
        PairingLabUiStatus.TRUST_ERROR
    }

    private fun trustRepository(identity: LabIdentity): DebugTrustRepository {
        val localDeviceId = identity.publicIdentity().deviceId()
        return try {
            DebugTrustRepository(appContext, profileId, localDeviceId)
        } finally {
            localDeviceId.fill(0)
        }
    }

    private fun refreshDeviceDirectory(trust: DebugTrustRepository): DeviceDirectory {
        val localId = trust.localDeviceId()
        val trustedPeers = try {
            trust.listAuthorizedPeers()
        } catch (error: Exception) {
            localId.fill(0)
            throw error
        }
        try {
            val identities = trustedPeers.map { peer -> directoryIdentity(peer) }
            val directory: DeviceDirectory
            var created = false
            synchronized(operationLock) {
                val current = deviceDirectory
                if (current == null) {
                    directory = DeviceDirectory(localId)
                    deviceDirectory = directory
                    created = true
                } else {
                    val currentLocalId = current.snapshot().localDeviceId.copyBytes()
                    try {
                        if (!MessageDigest.isEqual(currentLocalId, localId)) throw DebugTrustStoreException()
                    } finally {
                        currentLocalId.fill(0)
                    }
                    directory = current
                }
            }
            directory.replaceTrusted(identities)
            if (created) {
                val subscription = directory.subscribe(::broadcastDeviceSnapshot)
                synchronized(operationLock) {
                    if (deviceDirectory === directory) deviceDirectorySubscription = subscription
                    else subscription.close()
                }
            }
            return directory
        } finally {
            localId.fill(0)
        }
    }

    private fun directoryIdentity(peer: LabPublicIdentity): AuthorizedDeviceIdentity {
        val id = peer.deviceId()
        val signing = peer.signingPublicKey()
        val static = peer.staticPublicKey()
        return try {
            AuthorizedDeviceIdentity(id, signing, static)
        } finally {
            id.fill(0)
            signing.fill(0)
            static.fill(0)
        }
    }

    private fun broadcastDeviceSnapshot(snapshot: DeviceSnapshot) {
        val observers = synchronized(operationLock) { deviceObservers.values.toList() }
        observers.forEach { it.deliver(snapshot) }
    }

    private fun ensurePersistedTrustMatches(trust: DebugTrustRepository, expected: LabPublicIdentity) {
        val id = expected.deviceId()
        val persisted = try {
            trust.lookupTrustedPeer(id)
        } finally {
            id.fill(0)
        } ?: throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
        if (!samePublicIdentity(expected, persisted)) {
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        }
        try {
            persisted.validate()
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        }
    }

    private fun samePublicIdentity(left: LabPublicIdentity, right: LabPublicIdentity): Boolean {
        val leftId = left.deviceId()
        val rightId = right.deviceId()
        val leftSigning = left.signingPublicKey()
        val rightSigning = right.signingPublicKey()
        val leftStatic = left.staticPublicKey()
        val rightStatic = right.staticPublicKey()
        return try {
            MessageDigest.isEqual(leftId, rightId) &&
                MessageDigest.isEqual(leftSigning, rightSigning) &&
                MessageDigest.isEqual(leftStatic, rightStatic)
        } finally {
            leftId.fill(0)
            rightId.fill(0)
            leftSigning.fill(0)
            rightSigning.fill(0)
            leftStatic.fill(0)
            rightStatic.fill(0)
        }
    }

    private fun installSession(
        op: Operation?,
        session: EstablishedSession,
        trust: DebugTrustRepository,
        recoveryHost: String?,
        authenticatedEndpoint: RecoveryEndpoint? = null,
        recoveryGeneration: Long? = null,
        recoveryAttempt: DurableRecoveryAttempt? = null,
    ): Boolean {
        ensurePersistedTrustMatches(trust, session.peer)
        val directory = refreshDeviceDirectory(trust)
        val peerId = session.peer.deviceId()
        try {
            if (op == null && (recoveryAttempt == null || recoveryGeneration == null)) {
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            if (recoveryAttempt != null) {
                val expectedId = recoveryAttempt.deviceId.copyBytes()
                try {
                    if (!MessageDigest.isEqual(expectedId, peerId)) {
                        throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                    }
                } finally {
                    expectedId.fill(0)
                }
            }
            val generation = recoveryGeneration ?: nextSessionGeneration.incrementAndGet()
            if (generation <= 0L) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            if (recoveryGeneration == null && !directory.beginSession(peerId, generation)) {
                throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
            }
            val runtime = SessionRuntime(
                initialSession = session,
                trust = trust,
                directory = directory,
                generation = generation,
                originalLanHost = recoveryHost,
                initialAuthenticatedEndpoint = authenticatedEndpoint,
                recoveringSession = recoveryAttempt != null,
            )
            var previous: SessionRuntime? = null
            val accepted = synchronized(operationLock) {
                val recoveryBlocked = recoveryAttempt?.let {
                    deviceIdHex(it.deviceId) in blockedDurablePeerIds
                } ?: false
                val operationAccepted = op?.let { operation === it && !it.finished.get() } ?: run {
                    operation == null && durableAttempt === recoveryAttempt &&
                        recoveryAttempt?.isCancelled() == false && activeSession == null && !recoveryBlocked
                }
                if (!operationAccepted || closed.get()) {
                    false
                } else {
                    previous = activeSession
                    activeSession = runtime
                    op?.transport = null // the established session now owns the connected carrier
                    true
                }
            }
            if (!accepted) {
                directory.updateConnectionState(
                    peerId,
                    generation,
                    DeviceConnectionState(DeviceConnectionStatus.DISCONNECTED, DeviceDisconnectReason.CANCELLED),
                )
                return false
            }
            previous?.requestDisconnect(SessionCloseReason.SUPERSEDED)
            try {
                sessionWorker.execute { runtime.run() }
            } catch (_: Exception) {
                synchronized(operationLock) {
                    if (activeSession === runtime) activeSession = null
                }
                directory.updateConnectionState(
                    peerId,
                    generation,
                    DeviceConnectionState(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
                session.close()
                throw PairingLabException(PairingLabErrorCode.TRANSPORT)
            }
            return true
        } finally {
            peerId.fill(0)
        }
    }

    private fun beginBusyOperation(profileLoad: Boolean = false): Operation? {
        return synchronized(operationLock) {
            if (closed.get() || operation != null) return@synchronized null
            Operation(profileLoad = profileLoad).also { operation = it }
        }
    }

    private fun finishOperation(op: Operation, status: PairingLabUiStatus) {
        synchronized(operationLock) {
            if (op.finished.compareAndSet(false, true)) op.terminalStatus = status
        }
    }

    private fun clearOperation(expected: Operation) {
        var startResume = false
        synchronized(operationLock) {
            if (operation === expected) {
                operation = null
                postStatus(expected.terminalStatus ?: PairingLabUiStatus.FAILED)
                startResume = resumeRequested && profileReady && !closed.get() && !instrumentedTestMode
                if (!profileReady) resumeRequested = false
            }
        }
        if (startResume) {
            startInternetNetworkMonitor()
            startDurableRecoveryDiscovery()
            startCachedAutomaticResumes()
        }
    }

    private fun requireActive(op: Operation) {
        if (closed.get() || op.finished.get() || op.cancellation.isCancelled) {
            throw PairingLabException(PairingLabErrorCode.CANCELLED)
        }
    }

    private fun postOperationStatus(op: Operation, status: PairingLabUiStatus) {
        synchronized(operationLock) {
            if (operation === op && !op.finished.get()) postStatus(status)
        }
    }

    private fun onState(op: Operation, state: PairingLabState) {
        val status = when (state) {
            PairingLabState.IDLE, PairingLabState.INVITATION_READY -> PairingLabUiStatus.CONNECTING
            PairingLabState.CONNECTING -> PairingLabUiStatus.CONNECTING
            PairingLabState.NOISE_HANDSHAKE -> PairingLabUiStatus.HANDSHAKE
            PairingLabState.IDENTITY_BINDING -> PairingLabUiStatus.VERIFYING_IDENTITY
            PairingLabState.AWAITING_LOCAL_APPROVAL -> PairingLabUiStatus.AWAITING_SAS
            PairingLabState.CONFIRMATION_EXCHANGE -> PairingLabUiStatus.CONFIRMING
            PairingLabState.PERSISTING_TRUST -> PairingLabUiStatus.SAVING_TRUST
            // Publish terminal states only after the worker has released its resources.
            else -> return
        }
        postOperationStatus(op, status)
    }

    private fun statusFor(code: PairingLabErrorCode): PairingLabUiStatus = when (code) {
        PairingLabErrorCode.TRUST_FAILURE -> PairingLabUiStatus.TRUST_ERROR
        PairingLabErrorCode.EXPIRED -> PairingLabUiStatus.EXPIRED
        PairingLabErrorCode.CANCELLED -> PairingLabUiStatus.CANCELLED
        PairingLabErrorCode.REJECTED -> PairingLabUiStatus.REJECTED
        PairingLabErrorCode.TIMEOUT -> PairingLabUiStatus.TIMED_OUT
        else -> PairingLabUiStatus.FAILED
    }

    private fun postStatus(status: PairingLabUiStatus) {
        android.util.Log.i("KryptoPassPairing", "Device state: ${status.name}")
        val revision = statusRevision.incrementAndGet()
        mainHandler.post {
            if (!closed.get() && statusRevision.get() == revision) ui.onStatus(status)
        }
    }

    private fun recoveryLog(phase: String, reason: String, durationNanos: Long? = null) {
        val duration = durationNanos?.let {
            " duration_ms=${TimeUnit.NANOSECONDS.toMillis(it).coerceAtLeast(0L)}"
        }.orEmpty()
        android.util.Log.i("KryptoPassRecovery", "phase=$phase reason=$reason$duration")
    }

    private inner class SessionRuntime(
        initialSession: EstablishedSession,
        private val trust: DebugTrustRepository,
        private val directory: DeviceDirectory,
        val generation: Long,
        private val originalLanHost: String?,
        initialAuthenticatedEndpoint: RecoveryEndpoint?,
        recoveringSession: Boolean,
    ) {
        @Volatile
        private var session = initialSession
        fun connectionInfo(): org.kryptopass.pairinglab.LabConnectionInfo? {
            val connection = directory.snapshot().devices.firstOrNull { it.deviceId == deviceId }?.connection
            if (connection?.status != DeviceConnectionStatus.CONNECTED || !isCurrent() || completed.get() || request.get() != null) return null
            return session.connectionInfo()
        }
        private val expectedPeer = initialSession.peer
        private val request = AtomicReference<SessionCloseReason?>(null)
        private val completed = AtomicBoolean(false)
        private val peerIdBytes = expectedPeer.deviceId()
        private val peerId = DeviceId(peerIdBytes)
        private val metadataTransitionLock = Any()
        private val humanStopRequested = AtomicBoolean(false)
        val deviceId: DeviceId
            get() = peerId
        private val recoveryEndpoint = AtomicReference<RecoveryEndpoint?>(null)
        private val authenticatedEndpoint = AtomicReference(initialAuthenticatedEndpoint)
        private val recoveryTransport = AtomicReference<DebugWebRtcTransport?>(null)
        private val recoveryCancellation = AtomicReference<PairingLabCancellation?>(null)
        private val networkProbeRequested = AtomicBoolean(false)
        private var recoverySignalRevision = recoverySignal.snapshot().revision
        private val retryRandom = SecureRandom()
        @Volatile
        private var metadataCommitFailed = false
        private var hasConnectedOnce = false
        private var recoveryAttempts = 0
        private var recoveryWindowStarted = false
        private var recoveryWindowDeadlineNanos = 0L
        private var recoveringSession = recoveringSession
        private var connectedSince = 0L
        val handle = SessionHandle(
            deviceId = peerId,
            generation = generation,
            isActiveProvider = { isCurrent() && !completed.get() && request.get() == null },
            disconnectRequest = { reason -> if (isCurrent()) requestDisconnect(reason) },
        )

        fun isCompleted(): Boolean = completed.get()

        fun markHumanStopPending() {
            humanStopRequested.set(true)
        }

        fun updateDurableEndpoint(endpoint: LanPeerEndpoint) {
            val idHex = deviceIdHex(peerId)
            if (endpoint.mode != DURABLE_MODE || endpoint.deviceIdHint != idHex ||
                !DebugLanAddress.isAllowed(endpoint.host) || endpoint.port !in 1..65535
            ) return
            val lanEndpoint = RecoveryEndpoint(endpoint.host, endpoint.port, durableMode = true)
            while (true) {
                val current = recoveryEndpoint.get()
                if (current?.isInternetMode == true || authenticatedEndpoint.get()?.isInternetMode == true) return
                if (recoveryEndpoint.compareAndSet(current, lanEndpoint)) {
                    recoverySignal.signal()
                    return
                }
            }
        }

        fun requestNetworkProbe() {
            networkProbeRequested.set(true)
        }

        fun requestDisconnect(reason: SessionCloseReason): Boolean {
            var persistenceOk = true
            var newlyRequested = false
            synchronized(metadataTransitionLock) {
                // Set the stop request before writing the disabled tombstone. A racing Hello
                // commit uses this same lock and can never re-enable intent after the stop.
                if (reason == SessionCloseReason.USER_REQUESTED) {
                    humanStopRequested.set(true)
                }
                if (request.get() == null) {
                    newlyRequested = request.compareAndSet(null, reason)
                }
                if (reason == SessionCloseReason.USER_REQUESTED && !instrumentedTestMode) {
                    persistenceOk = disableRecoveryIntent(peerId)
                    if (!persistenceOk) {
                        metadataCommitFailed = true
                        synchronized(operationLock) { blockedDurablePeerIds += deviceIdHex(peerId) }
                    }
                }
                if (newlyRequested && !completed.get()) {
                    directory.updateConnectionState(
                        peerIdBytes,
                        generation,
                        DeviceConnectionState(DeviceConnectionStatus.CLOSING, disconnectReason(reason)),
                    )
                }
            }
            if (!persistenceOk) postStatus(PairingLabUiStatus.TRUST_ERROR)
            if (!newlyRequested && request.get() == null && completed.get()) return persistenceOk
            recoveryCancellation.get()?.cancel()
            recoveryTransport.get()?.cancel()
            recoverySignal.signal()
            return persistenceOk
        }

        fun run() {
            var termination: Termination? = null
            try {
                while (true) {
                    val result = runCurrentSession()
                    if (!canRecover(result)) {
                        termination = result
                        return
                    }
                    // Do not send an authenticated close on a recoverable failure; the peer's
                    // resume listener owns replacing this transport with fresh Noise state.
                    session.close()
                    val recovery = recover(result.reason)
                    if (recovery.session != null) {
                        session = recovery.session
                        recoveringSession = true
                        continue
                    }
                    termination = recovery.termination ?: result
                    return
                }
            } catch (_: Exception) {
                termination = Termination(
                    DeviceConnectionStatus.FAILURE,
                    DeviceDisconnectReason.PROTOCOL_ERROR,
                    SessionCloseReason.PROTOCOL_ERROR,
                )
            } finally {
                val result = termination ?: Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.CANCELLED,
                )
                if (result.recoveryTrigger == null) {
                    result.closeReason?.let(::sendClose)
                }
                session.close()
                directory.updateConnectionState(
                    peerIdBytes,
                    generation,
                    DeviceConnectionState(result.status, result.reason),
                )
                completed.set(true)
                synchronized(operationLock) {
                    if (activeSession === this) {
                        activeSession = null
                        if (operation == null) postStatus(
                            if (result.status == DeviceConnectionStatus.FAILURE) PairingLabUiStatus.CONNECTION_ERROR
                            else PairingLabUiStatus.CLOSED,
                        )
                    }
                    if (result.reason == DeviceDisconnectReason.TRUST_REVOKED ||
                        result.reason == DeviceDisconnectReason.PROTOCOL_ERROR || metadataCommitFailed
                    ) {
                        blockedDurablePeerIds += deviceIdHex(peerId)
                    }
                }
                if (metadataCommitFailed || result.reason == DeviceDisconnectReason.TRUST_REVOKED) {
                    postStatus(PairingLabUiStatus.TRUST_ERROR)
                }
                // Device ids are public and remain usable by a retained, now-inactive handle.
            }
        }

        private fun runCurrentSession(): Termination {
            val helloDeadline = deadlineAfter(System.nanoTime(), HELLO_TIMEOUT_NANOS)
            request.get()?.let { reason ->
                return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(reason), reason)
            }
            if (!trustMatches()) {
                return Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.TRUST_REVOKED,
                    SessionCloseReason.TRUST_REVOKED,
                )
            }
            return try {
                request.get()?.let { reason ->
                    return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(reason), reason)
                }
                val localId = session.localDeviceId()
                try {
                    session.sendMessage(
                        MessageType.MESSAGE_TYPE_SESSION_HELLO,
                        SessionHello(
                            session_version = SESSION_VERSION,
                            device_id = ByteString.of(*localId),
                            reconnect_port = 0,
                        ),
                        SESSION_IO_TIMEOUT_MS,
                    )
                } finally {
                    localId.fill(0)
                }
                runLoop(helloDeadline)
            } catch (_: DebugTrustStoreException) {
                Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.TRUST_REVOKED,
                    SessionCloseReason.TRUST_REVOKED,
                )
            } catch (error: PairingLabTransportException) {
                transportTermination(error.error)
            } catch (error: PairingLabException) {
                when (error.code) {
                    PairingLabErrorCode.CANCELLED -> requestedTermination()
                    PairingLabErrorCode.IDENTITY_MISMATCH,
                    PairingLabErrorCode.TRUST_FAILURE -> Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        DeviceDisconnectReason.TRUST_REVOKED,
                        SessionCloseReason.TRUST_REVOKED,
                    )
                    PairingLabErrorCode.PROTOCOL -> Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.PROTOCOL_ERROR,
                        SessionCloseReason.PROTOCOL_ERROR,
                    )
                    PairingLabErrorCode.TRANSPORT,
                    PairingLabErrorCode.TIMEOUT,
                    PairingLabErrorCode.CLOSED -> {
                        if (hasConnectedOnce) recoverableTransportTermination()
                        else Termination(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR)
                    }
                    else -> Termination(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.PROTOCOL_ERROR)
                }
            } catch (_: Exception) {
                Termination(
                    DeviceConnectionStatus.FAILURE,
                    DeviceDisconnectReason.PROTOCOL_ERROR,
                    SessionCloseReason.PROTOCOL_ERROR,
                )
            }
        }

        private fun transportTermination(error: PairingLabTransportError): Termination {
            request.get()?.let { return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(it), it) }
            if (error == PairingLabTransportError.CANCELLED) {
                return Termination(DeviceConnectionStatus.DISCONNECTED, DeviceDisconnectReason.CANCELLED)
            }
            return if (hasConnectedOnce) recoverableTransportTermination()
            else Termination(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR)
        }

        private fun recoverableTransportTermination() = Termination(
            DeviceConnectionStatus.RECONNECTING,
            DeviceDisconnectReason.TRANSPORT_ERROR,
            recoveryTrigger = DeviceDisconnectReason.TRANSPORT_ERROR,
        )

        private fun requestedTermination(): Termination {
            val reason = request.get()
            return if (reason == null) {
                Termination(DeviceConnectionStatus.DISCONNECTED, DeviceDisconnectReason.CANCELLED)
            } else {
                Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(reason), reason)
            }
        }

        private fun canRecover(termination: Termination): Boolean =
            hasConnectedOnce && termination.recoveryTrigger != null && recoveryEndpoint.get() != null &&
                request.get() == null && !closed.get()

        private fun runLoop(helloDeadline: Long): Termination {
            var nextTrustCheck = deadlineAfter(System.nanoTime(), TRUST_CHECK_INTERVAL_NANOS)
            var connected = false
            var lastReceivedNonce: Long? = null
            var pendingNonce: Long? = null
            var nextOutboundNonce = 1L
            var nextPingAt = Long.MAX_VALUE
            var pongDeadline = Long.MAX_VALUE
            val rateLimiter = ControlRateLimiter()

            while (true) {
                request.get()?.let { reason ->
                    return Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        disconnectReason(reason),
                        reason,
                    )
                }

                var now = System.nanoTime()
                if (connected && connectedSince != 0L) resetBudgetAfterStableConnection(now, connectedSince)
                if (now - nextTrustCheck >= 0L) {
                    if (!trustMatches()) {
                        return Termination(
                            DeviceConnectionStatus.DISCONNECTED,
                            DeviceDisconnectReason.TRUST_REVOKED,
                            SessionCloseReason.TRUST_REVOKED,
                        )
                    }
                    nextTrustCheck = deadlineAfter(now, TRUST_CHECK_INTERVAL_NANOS)
                }
                if (!connected && now - helloDeadline >= 0L) {
                    return Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.HELLO_TIMEOUT,
                        SessionCloseReason.PROTOCOL_ERROR,
                    )
                }
                if (connected && pendingNonce != null && now - pongDeadline >= 0L) {
                    return Termination(
                        DeviceConnectionStatus.RECONNECTING,
                        DeviceDisconnectReason.HEARTBEAT_TIMEOUT,
                        recoveryTrigger = DeviceDisconnectReason.HEARTBEAT_TIMEOUT,
                    )
                }
                if (connected && pendingNonce == null &&
                    (now - nextPingAt >= 0L || networkProbeRequested.get())
                ) {
                    if (nextOutboundNonce == 0L) {
                        return Termination(
                            DeviceConnectionStatus.FAILURE,
                            DeviceDisconnectReason.PROTOCOL_ERROR,
                            SessionCloseReason.PROTOCOL_ERROR,
                        )
                    }
                    val probeRequested = networkProbeRequested.getAndSet(false)
                    recoveryLog("heartbeat", if (probeRequested) "network_change" else "interval")
                    val nonce = nextOutboundNonce
                    session.sendMessage(
                        MessageType.MESSAGE_TYPE_SESSION_PING,
                        SessionPing(nonce = nonce),
                        SESSION_IO_TIMEOUT_MS,
                    )
                    nextOutboundNonce++ // uint64 wrap is ordered until the non-zero space is exhausted.
                    pendingNonce = nonce
                    now = System.nanoTime()
                    pongDeadline = deadlineAfter(now, PONG_TIMEOUT_NANOS)
                    nextPingAt = deadlineAfter(now, PING_INTERVAL_NANOS)
                }

                val currentTime = System.nanoTime()
                var waitNanos = RECEIVE_POLL_NANOS
                waitNanos = minRemaining(waitNanos, nextTrustCheck, currentTime)
                if (!connected) waitNanos = minRemaining(waitNanos, helloDeadline, currentTime)
                if (connected && pendingNonce != null) waitNanos = minRemaining(waitNanos, pongDeadline, currentTime)
                if (connected && pendingNonce == null) waitNanos = minRemaining(waitNanos, nextPingAt, currentTime)
                val timeoutMillis = ((waitNanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI)
                    .coerceIn(1L, MAX_RECEIVE_TIMEOUT_MILLIS)
                val decoded = session.receiveMessage(timeoutMillis) ?: continue
                now = System.nanoTime()
                if (!connected && now - helloDeadline >= 0L) {
                    return Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.HELLO_TIMEOUT,
                        SessionCloseReason.PROTOCOL_ERROR,
                    )
                }
                if (connected && pendingNonce != null && now - pongDeadline >= 0L) {
                    return Termination(
                        DeviceConnectionStatus.RECONNECTING,
                        DeviceDisconnectReason.HEARTBEAT_TIMEOUT,
                        recoveryTrigger = DeviceDisconnectReason.HEARTBEAT_TIMEOUT,
                    )
                }
                if (!rateLimiter.allow(now) || decoded.channel != Channel.CONTROL) {
                    return Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.PROTOCOL_ERROR,
                        SessionCloseReason.PROTOCOL_ERROR,
                    )
                }

                when (decoded.messageType) {
                    MessageType.MESSAGE_TYPE_SESSION_HELLO -> {
                        if (connected) {
                            return Termination(
                                DeviceConnectionStatus.FAILURE,
                                DeviceDisconnectReason.PROTOCOL_ERROR,
                                SessionCloseReason.PROTOCOL_ERROR,
                            )
                        }
                        val hello = decoded.payload as? SessionHello ?: return protocolFailure()
                        val remoteId = hello.device_id.toByteArray()
                        val authenticatedId = expectedPeer.deviceId()
                        val valid = try {
                            hello.session_version == SESSION_VERSION && MessageDigest.isEqual(remoteId, authenticatedId)
                        } finally {
                            remoteId.fill(0)
                            authenticatedId.fill(0)
                        }
                        if (!valid) return protocolFailure()
                        var notifyReconnected = false
                        synchronized(metadataTransitionLock) {
                            synchronized(operationLock) {
                                if (request.get() != null || humanStopRequested.get() || activeSession !== this) {
                                    return requestedTermination()
                                }
                                if (!persistAuthenticatedRecoveryRoute(hello.reconnect_port)) {
                                    if (request.get() != null || humanStopRequested.get() || activeSession !== this) {
                                        return requestedTermination()
                                    }
                                    metadataCommitFailed = true
                                    return Termination(
                                        DeviceConnectionStatus.FAILURE,
                                        DeviceDisconnectReason.TRUST_REVOKED,
                                    )
                                }
                                connected = true
                                connectedSince = now
                                hasConnectedOnce = true
                                if (!directory.updateConnectionState(
                                        peerIdBytes,
                                        generation,
                                        DeviceConnectionState(DeviceConnectionStatus.CONNECTED),
                                        DeviceRuntimeMetadata(System.currentTimeMillis()),
                                    )
                                ) {
                                    return Termination(
                                        DeviceConnectionStatus.DISCONNECTED,
                                        DeviceDisconnectReason.SUPERSEDED,
                                    )
                                }
                                if (recoveringSession) {
                                    recoveringSession = false
                                    notifyReconnected = true
                                }
                            }
                        }
                        startDurableRecoveryDiscovery()
                        startInternetNetworkMonitor()
                        if (notifyReconnected && request.get() == null && !humanStopRequested.get()) {
                            postStatus(PairingLabUiStatus.RECONNECTED)
                        }
                        nextPingAt = deadlineAfter(now, PING_INTERVAL_NANOS)
                    }
                    MessageType.MESSAGE_TYPE_SESSION_PING -> {
                        if (!connected) return protocolFailure()
                        val ping = decoded.payload as? SessionPing ?: return protocolFailure()
                        val nonce = ping.nonce
                        val previous = lastReceivedNonce
                        val expectedNonce = if (previous == null) 1L else previous + 1L
                        if (nonce == 0L || nonce != expectedNonce) {
                            return protocolFailure()
                        }
                        lastReceivedNonce = nonce
                        session.sendMessage(
                            MessageType.MESSAGE_TYPE_SESSION_PONG,
                            SessionPong(nonce = nonce),
                            SESSION_IO_TIMEOUT_MS,
                        )
                    }
                    MessageType.MESSAGE_TYPE_SESSION_PONG -> {
                        if (!connected) return protocolFailure()
                        val pong = decoded.payload as? SessionPong ?: return protocolFailure()
                        if (pendingNonce == null || pong.nonce != pendingNonce) return protocolFailure()
                        pendingNonce = null
                        nextPingAt = deadlineAfter(now, PING_INTERVAL_NANOS)
                    }
                    MessageType.MESSAGE_TYPE_SESSION_CLOSE -> {
                        val close = decoded.payload as? SessionClose ?: return protocolFailure()
                        return when (close.reason) {
                            SessionCloseReason.USER_REQUESTED.wireValue -> {
                                if (!disableIntentForRemoteUserRequest()) {
                                    metadataCommitFailed = true
                                    synchronized(operationLock) { blockedDurablePeerIds += deviceIdHex(peerId) }
                                }
                                Termination(
                                    DeviceConnectionStatus.DISCONNECTED,
                                    DeviceDisconnectReason.REMOTE_CLOSED,
                                )
                            }
                            SessionCloseReason.TRUST_REVOKED.wireValue -> Termination(
                                DeviceConnectionStatus.DISCONNECTED,
                                DeviceDisconnectReason.TRUST_REVOKED,
                            )
                            SessionCloseReason.PROTOCOL_ERROR.wireValue -> Termination(
                                DeviceConnectionStatus.DISCONNECTED,
                                DeviceDisconnectReason.PROTOCOL_ERROR,
                            )
                            else -> Termination(
                                DeviceConnectionStatus.DISCONNECTED,
                                DeviceDisconnectReason.REMOTE_CLOSED,
                            )
                        }
                    }
                    else -> return protocolFailure()
                }
            }
        }

        private fun disableIntentForRemoteUserRequest(): Boolean = synchronized(metadataTransitionLock) {
            humanStopRequested.set(true)
            instrumentedTestMode || disableRecoveryIntent(peerId)
        }

        /** Only a Noise-authenticated SessionHello may commit routing metadata. */
        private fun persistAuthenticatedRecoveryRoute(reconnectPort: Int): Boolean =
            synchronized(metadataTransitionLock) {
                if (instrumentedTestMode) return@synchronized true
                if (request.get() != null || humanStopRequested.get() || !isCurrent()) return@synchronized false
                val localId = session.localDeviceId()
                try {
                    val localHex = localId.toLowerHex()
                    val remoteHex = deviceIdHex(peerId)
                    val candidate = synchronized(operationLock) { durableEndpoints[remoteHex] }
                        ?.takeIf { it.mode == DURABLE_MODE && it.deviceIdHint == remoteHex }
                        ?.let { RecoveryEndpoint(it.host, it.port, durableMode = true) }
                    val actualHandshakeEndpoint = authenticatedEndpoint.get()
                    val routeHost = actualHandshakeEndpoint?.host ?: originalLanHost
                    val routePort = if (actualHandshakeEndpoint?.durableMode == true) {
                        actualHandshakeEndpoint.port
                    } else {
                        reconnectPort.takeIf { it in 1..65535 } ?: 0
                    }
                    val modeMatchesAdvertisedEndpoint = candidate != null &&
                        candidate.host == routeHost && candidate.port == routePort
                    val endpoint = if (actualHandshakeEndpoint?.isInternetMode == true) {
                        actualHandshakeEndpoint.takeIf(::isValidRecoveryEndpoint)
                    } else if (routeHost != null && routePort in 1..65535) {
                        RecoveryEndpoint(
                            routeHost,
                            routePort,
                            durableMode = actualHandshakeEndpoint?.durableMode == true || modeMatchesAdvertisedEndpoint,
                        )
                    } else null
                    val record = DebugRecoveryRoute(
                        remoteDeviceIdHex = remoteHex,
                        localDeviceIdHex = localHex,
                        host = endpoint?.host.orEmpty(),
                        port = endpoint?.port ?: 0,
                        durableMode = endpoint?.durableMode == true,
                        enabled = true,
                        relayOrigin = endpoint?.relayOrigin,
                        roomHex = endpoint?.roomHex,
                    )
                    if (!recoveryMetadata.save(record)) return@synchronized false
                    recoveryEndpoint.set(endpoint)
                    synchronized(operationLock) {
                        resumeRequested = true
                        autoTriedEndpointKeys.removeAll { it.startsWith("$remoteHex|") }
                    }
                    true
                } finally {
                    localId.fill(0)
                }
            }

        private fun protocolFailure() = Termination(
            DeviceConnectionStatus.FAILURE,
            DeviceDisconnectReason.PROTOCOL_ERROR,
            SessionCloseReason.PROTOCOL_ERROR,
        )

        private fun trustMatches(): Boolean {
            val current = try {
                trust.lookupTrustedPeer(peerIdBytes)
            } catch (_: Exception) {
                return false
            } ?: return false
            return try {
                current.validate()
                samePublicIdentity(expectedPeer, current)
            } catch (_: Exception) {
                false
            }
        }

        private fun sendClose(reason: SessionCloseReason) {
            try {
                session.sendMessage(
                    MessageType.MESSAGE_TYPE_SESSION_CLOSE,
                    SessionClose(reason = reason.wireValue),
                    SESSION_IO_TIMEOUT_MS,
                )
            } catch (_: Exception) {
                // Closing is best-effort; local resources are still released by the owner worker.
            }
        }

        private fun isCurrent(): Boolean = synchronized(operationLock) {
            activeSession === this && activeSession?.generation == generation
        }

        private fun disconnectReason(reason: SessionCloseReason): DeviceDisconnectReason = when (reason) {
            SessionCloseReason.USER_REQUESTED -> DeviceDisconnectReason.USER_REQUESTED
            SessionCloseReason.APP_CLOSING -> DeviceDisconnectReason.APP_CLOSING
            SessionCloseReason.SUPERSEDED -> DeviceDisconnectReason.SUPERSEDED
            SessionCloseReason.TRUST_REVOKED -> DeviceDisconnectReason.TRUST_REVOKED
            SessionCloseReason.PROTOCOL_ERROR -> DeviceDisconnectReason.PROTOCOL_ERROR
        }

        private fun minRemaining(current: Long, deadline: Long, now: Long): Long =
            minOf(current, maxOf(1L, deadline - now))

        private fun deadlineAfter(now: Long, durationNanos: Long): Long = now + durationNanos

        private fun resetBudgetAfterStableConnection(now: Long, connectedSince: Long) {
            if (recoveryWindowStarted && recoveryAttempts > 0 && now - connectedSince >= STABLE_CONNECTION_RESET_NANOS) {
                recoveryAttempts = 0
                recoveryWindowStarted = false
                recoveryWindowDeadlineNanos = 0L
            }
        }

        private fun recover(triggerReason: DeviceDisconnectReason): RecoveryResult {
            if (recoveryEndpoint.get() == null) return RecoveryResult(
                termination = Termination(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
            )
            if (!recoveryWindowStarted) {
                val nowNanos = System.nanoTime()
                recoveryWindowDeadlineNanos = deadlineAfter(nowNanos, RECOVERY_WINDOW_NANOS)
                recoveryWindowStarted = true
            }
            // The legacy callback enum remains stable; the device snapshot carries RECONNECTING.
            postStatus(PairingLabUiStatus.CONNECTING)

            while (request.get() == null && !closed.get()) {
                val now = System.nanoTime()
                val remainingNanos = recoveryWindowDeadlineNanos - now
                if (remainingNanos <= 0L || recoveryAttempts >= MAX_RECOVERY_ATTEMPTS) {
                    return RecoveryResult(
                        termination = Termination(
                            DeviceConnectionStatus.FAILURE,
                            DeviceDisconnectReason.TRANSPORT_ERROR,
                        ),
                    )
                }
                val attempt = recoveryAttempts + 1
                val signalSnapshot = recoverySignal.snapshot()
                val eventBeforeBackoff = signalSnapshot.revision != recoverySignalRevision
                recoverySignalRevision = signalSnapshot.revision
                val endpointAtSchedule = recoveryEndpoint.get() ?: continue
                val requiresInternet = endpointAtSchedule.isInternetMode
                val delayMillis = if (eventBeforeBackoff) 0L else jitteredBackoffMillis(attempt)
                val delayNanos = TimeUnit.MILLISECONDS.toNanos(delayMillis)
                val retryAtNanos = deadlineAfter(now, delayNanos)
                if (retryAtNanos - recoveryWindowDeadlineNanos >= 0L) {
                    return RecoveryResult(
                        termination = Termination(
                            DeviceConnectionStatus.FAILURE,
                            DeviceDisconnectReason.TRANSPORT_ERROR,
                        ),
                    )
                }
                val nowEpochMillis = System.currentTimeMillis()
                val retryAtEpochMillis = nowEpochMillis + TimeUnit.NANOSECONDS.toMillis(delayNanos)
                val displayDeadlineEpochMillis = nowEpochMillis +
                    ((remainingNanos + NANOS_PER_MILLI - 1L) / NANOS_PER_MILLI)
                directory.updateConnectionState(
                    peerIdBytes,
                    generation,
                    DeviceConnectionState(
                        status = DeviceConnectionStatus.RECONNECTING,
                        reason = triggerReason,
                        recovery = DeviceRecoveryInfo(
                            attempt = attempt,
                            maxAttempts = MAX_RECOVERY_ATTEMPTS,
                            nextAttemptAtEpochMillis = retryAtEpochMillis,
                            deadlineEpochMillis = displayDeadlineEpochMillis,
                            triggerReason = triggerReason,
                        ),
                    ),
                )
                recoveryLog(
                    "session_backoff",
                    if (eventBeforeBackoff) "network_change" else "scheduled",
                )
                if (!waitUntil(retryAtNanos, recoveryWindowDeadlineNanos, signalSnapshot.revision, requiresInternet)) {
                    return if (request.get() != null || closed.get()) {
                        requestedRecoveryTermination()
                    } else {
                        RecoveryResult(termination = trustRevokedTermination())
                    }
                }
                if (request.get() != null || closed.get()) return requestedRecoveryTermination()
                if (recoveryWindowDeadlineNanos - System.nanoTime() <= 0L) {
                    return RecoveryResult(
                        termination = Termination(
                            DeviceConnectionStatus.FAILURE,
                            DeviceDisconnectReason.TRANSPORT_ERROR,
                        ),
                    )
                }

                recoveryAttempts = attempt
                val timeoutMillis = remainingRecoveryMillis()
                if (timeoutMillis <= 0L) break
                val endpoint = recoveryEndpoint.get() ?: continue
                // Capture immediately before starting the attempt. Events during connect then
                // remain visible to the next iteration and can shorten exactly one later wait.
                recoverySignalRevision = recoverySignal.snapshot().revision
                val attemptStartedAt = System.nanoTime()
                when (val result = reconnectOnce(endpoint, timeoutMillis)) {
                    is ReconnectAttemptResult.Success -> {
                        recoveryLog("session_attempt", "connected", System.nanoTime() - attemptStartedAt)
                        // This endpoint has completed a fresh Noise handshake. A TXT result may
                        // guide this attempt, but is never saved unless it is the exact route used.
                        authenticatedEndpoint.set(result.endpoint)
                        return RecoveryResult(session = result.session)
                    }
                    is ReconnectAttemptResult.Stop -> {
                        recoveryLog("session_attempt", "stopped", System.nanoTime() - attemptStartedAt)
                        return RecoveryResult(termination = result.termination)
                    }
                    ReconnectAttemptResult.Retry -> {
                        recoveryLog("session_attempt", "retry", System.nanoTime() - attemptStartedAt)
                        if (request.get() != null) return requestedRecoveryTermination()
                    }
                }
            }
            return requestedRecoveryTermination()
        }

        private fun reconnectOnce(endpoint: RecoveryEndpoint, timeoutMillis: Long): ReconnectAttemptResult {
            if (timeoutMillis <= 0L) return ReconnectAttemptResult.Retry
            val attemptDeadlineNanos = deadlineAfter(System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(timeoutMillis))
            var transport: DebugWebRtcTransport? = null
            var identity: LabIdentity? = null
            var sessionId: ByteArray? = null
            var pendingEstablished: EstablishedSession? = null
            var transferred = false
            val cancellation = PairingLabCancellation()
            try {
                if (request.get() != null) {
                    return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                }
                identity = when (val loaded = identityStore.loadExisting(profileId)) {
                    is SecurityResult.Success -> loaded.value
                    is SecurityResult.Failure -> throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                }
                trust.validateExistingProfile()
                if (!trustMatchesExact(checkNotNull(identity), trust, expectedPeer)) {
                    throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                }
                if (request.get() != null) {
                    return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                }
                val attemptTransport = if (endpoint.isInternetMode) {
                    val localId = checkNotNull(identity).publicIdentity().deviceId()
                    val roomId = decodeLowerHex(checkNotNull(endpoint.roomHex), INTERNET_ROOM_BYTES)
                        ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                    try {
                        DebugWebRtcTransport.forInternetReconnect(
                            appContext,
                            checkNotNull(endpoint.relayOrigin),
                            roomId,
                            localId,
                        )
                    } finally {
                        localId.fill(0)
                        roomId.fill(0)
                    }
                } else if (endpoint.durableMode) {
                    val localId = checkNotNull(identity).publicIdentity().deviceId()
                    try {
                        DebugWebRtcTransport.forDurableReconnect(
                            appContext,
                            endpoint.host,
                            endpoint.port,
                            localId,
                        )
                    } finally {
                        localId.fill(0)
                    }
                } else {
                    DebugWebRtcTransport.forReconnect(appContext, endpoint.host, endpoint.port)
                }
                transport = attemptTransport
                recoveryTransport.set(attemptTransport)
                recoveryCancellation.set(cancellation)
                if (request.get() != null) {
                    return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                }
                if (endpoint.isInternetMode) {
                    prepareInternetIce(attemptTransport, checkNotNull(identity)) {
                        request.get() != null || closed.get()
                    }
                }
                val connectRemainingMillis = TimeUnit.NANOSECONDS.toMillis(attemptDeadlineNanos - System.nanoTime())
                if (connectRemainingMillis <= 0L) return ReconnectAttemptResult.Retry
                attemptTransport.connect(minOf(connectRemainingMillis, MAX_RESUME_CONNECT_MILLIS))
                sessionId = attemptTransport.copyNegotiatedSessionId()
                val clientTimeout = minOf(
                    remainingRecoveryMillis(),
                    TimeUnit.NANOSECONDS.toMillis(attemptDeadlineNanos - System.nanoTime()),
                    SESSION_TIMEOUT_MS,
                )
                if (clientTimeout <= 0L) return ReconnectAttemptResult.Retry
                val established = PairingLabClient(checkNotNull(identity)).reconnect(
                    expectedPeer = expectedPeer,
                    sessionId = checkNotNull(sessionId),
                    transport = attemptTransport,
                    trust = trust,
                    cancellation = cancellation,
                    timeoutMillis = clientTimeout,
                )
                pendingEstablished = established
                if (request.get() != null || recoveryWindowDeadlineNanos - System.nanoTime() <= 0L) {
                    established.close()
                    pendingEstablished = null
                    return if (request.get() != null) {
                        ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                    } else {
                        ReconnectAttemptResult.Retry
                    }
                }
                ensurePersistedTrustMatches(trust, expectedPeer)
                transferred = true
                pendingEstablished = null
                return ReconnectAttemptResult.Success(established, endpoint)
            } catch (error: PairingLabTransportException) {
                return if (error.error == PairingLabTransportError.CANCELLED) {
                    ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                } else {
                    ReconnectAttemptResult.Retry
                }
            } catch (error: PairingLabException) {
                return when (error.code) {
                    PairingLabErrorCode.IDENTITY_MISMATCH,
                    PairingLabErrorCode.TRUST_FAILURE -> ReconnectAttemptResult.Stop(Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        DeviceDisconnectReason.TRUST_REVOKED,
                        SessionCloseReason.TRUST_REVOKED,
                    ))
                    PairingLabErrorCode.PROTOCOL,
                    PairingLabErrorCode.CRYPTO,
                    PairingLabErrorCode.REMOTE_ABORTED -> ReconnectAttemptResult.Stop(Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.PROTOCOL_ERROR,
                        SessionCloseReason.PROTOCOL_ERROR,
                    ))
                    PairingLabErrorCode.CANCELLED,
                    PairingLabErrorCode.CLOSED -> ReconnectAttemptResult.Stop(
                        requestedRecoveryTermination().termination!!,
                    )
                    PairingLabErrorCode.TRANSPORT,
                    PairingLabErrorCode.TIMEOUT -> ReconnectAttemptResult.Retry
                    else -> ReconnectAttemptResult.Stop(Termination(
                        DeviceConnectionStatus.FAILURE,
                        DeviceDisconnectReason.PROTOCOL_ERROR,
                    ))
                }
            } catch (_: DebugTrustStoreException) {
                return ReconnectAttemptResult.Stop(Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.TRUST_REVOKED,
                    SessionCloseReason.TRUST_REVOKED,
                ))
            } catch (_: Exception) {
                return if (request.get() != null) {
                    ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
                } else {
                    ReconnectAttemptResult.Retry
                }
            } finally {
                pendingEstablished?.close()
                identity?.close()
                sessionId?.fill(0)
                recoveryCancellation.compareAndSet(cancellation, null)
                transport?.let {
                    recoveryTransport.compareAndSet(it, null)
                    if (!transferred) {
                        runCatching { it.cancel() }
                        runCatching { it.close() }
                    }
                }
            }
            return ReconnectAttemptResult.Retry
        }

        private fun requestedRecoveryTermination(): RecoveryResult {
            return RecoveryResult(termination = requestedTermination())
        }

        private fun waitUntil(
            deadlineNanos: Long,
            recoveryDeadlineNanos: Long,
            observedSignalRevision: Long,
            requiresInternet: Boolean,
        ): Boolean {
            var currentRevision = observedSignalRevision
            var nextTrustCheck = deadlineAfter(System.nanoTime(), TRUST_CHECK_INTERVAL_NANOS)
            var offlineSince: Long? = null
            while (request.get() == null && !closed.get()) {
                var now = System.nanoTime()
                if (now - nextTrustCheck >= 0L) {
                    if (!trustMatches()) return false
                    nextTrustCheck = deadlineAfter(now, TRUST_CHECK_INTERVAL_NANOS)
                }
                val snapshot = recoverySignal.snapshot()
                val action = DebugRecoverySignal.decide(
                    snapshot = snapshot,
                    requiresInternet = requiresInternet,
                    mayContinue = request.get() == null && !closed.get(),
                )
                if (action == DebugRecoverySignal.Action.STOP) return false
                if (snapshot.revision != currentRevision) {
                    currentRevision = snapshot.revision
                    if (action == DebugRecoverySignal.Action.ATTEMPT) {
                        offlineSince?.let { recoveryLog("session_backoff", "internet_restored", now - it) }
                        return true
                    }
                }
                if (action == DebugRecoverySignal.Action.WAIT_FOR_INTERNET && offlineSince == null) {
                    offlineSince = now
                    recoveryLog("session_backoff", "internet_unavailable")
                }
                val backoffRemaining = deadlineNanos - now
                val recoveryRemaining = recoveryDeadlineNanos - now
                if (recoveryRemaining <= 0L) return true
                if (action == DebugRecoverySignal.Action.ATTEMPT && backoffRemaining <= 0L) return true
                val waitRemaining = when {
                    action == DebugRecoverySignal.Action.WAIT_FOR_INTERNET -> recoveryRemaining
                    else -> minOf(backoffRemaining.coerceAtLeast(1L), recoveryRemaining)
                }
                now = System.nanoTime()
                val trustRemaining = (nextTrustCheck - now).coerceAtLeast(1L)
                val waitNanos = minOf(waitRemaining, trustRemaining)
                when (recoverySignal.awaitChange(currentRevision, waitNanos).outcome) {
                    DebugRecoverySignal.Outcome.CHANGED -> Unit
                    DebugRecoverySignal.Outcome.TIMED_OUT -> Unit
                    DebugRecoverySignal.Outcome.INTERRUPTED -> return false
                }
            }
            return false
        }

        private fun trustRevokedTermination() = Termination(
            DeviceConnectionStatus.DISCONNECTED,
            DeviceDisconnectReason.TRUST_REVOKED,
            SessionCloseReason.TRUST_REVOKED,
        )

        private fun remainingRecoveryMillis(): Long {
            val remaining = recoveryWindowDeadlineNanos - System.nanoTime()
            return if (remaining <= 0L) 0L else TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L)
        }

        private fun jitteredBackoffMillis(attempt: Int): Long {
            val base = RECOVERY_BACKOFF_MILLIS[attempt - 1]
            val range = (base / 5L).toInt()
            val jitter = if (range == 0) 0 else retryRandom.nextInt(range * 2 + 1) - range
            return (base + jitter).coerceAtLeast(1L)
        }

    }

    private data class Termination(
        val status: DeviceConnectionStatus,
        val reason: DeviceDisconnectReason,
        val closeReason: SessionCloseReason? = null,
        val recoveryTrigger: DeviceDisconnectReason? = null,
    )

    private data class RecoveryEndpoint(
        val host: String,
        val port: Int,
        val durableMode: Boolean = false,
        val relayOrigin: String? = null,
        val roomHex: String? = null,
    ) {
        val isInternetMode: Boolean
            get() = relayOrigin != null || roomHex != null
    }

    private data class RecoveryResult(
        val session: EstablishedSession? = null,
        val termination: Termination? = null,
    )

    private sealed class ReconnectAttemptResult {
        data class Success(val session: EstablishedSession, val endpoint: RecoveryEndpoint) : ReconnectAttemptResult()
        data class Stop(val termination: Termination) : ReconnectAttemptResult()
        object Retry : ReconnectAttemptResult()
    }

    private enum class DurableWaitResult {
        READY,
        CANCELLED,
        TRUST_REVOKED,
        WINDOW_EXPIRED,
    }

    private class ControlRateLimiter {
        private var windowStart = System.nanoTime()
        private var count = 0

        fun allow(now: Long): Boolean {
            if (now - windowStart >= CONTROL_RATE_WINDOW_NANOS) {
                windowStart = now
                count = 0
            }
            count++
            return count <= MAX_CONTROL_MESSAGES_PER_SECOND
        }
    }

    private class DeviceObserverSlot(private val observer: (DeviceSnapshot?) -> Unit) {
        private var disposed = false
        private var deliveredReadySnapshot = false
        private var lastRevision = -1L
        private var deliveredLoadingSnapshot = false

        @Synchronized
        fun deliver(value: DeviceSnapshot?) {
            if (disposed) return
            if (value == null) {
                if (deliveredReadySnapshot || deliveredLoadingSnapshot) return
                deliveredLoadingSnapshot = true
                invoke(value)
                return
            }
            if (value.revision <= lastRevision) return
            deliveredReadySnapshot = true
            lastRevision = value.revision
            invoke(value)
        }

        @Synchronized
        fun dispose(): Boolean {
            if (disposed) return false
            disposed = true
            return true
        }

        private fun invoke(value: DeviceSnapshot?) {
            try {
                observer(value)
            } catch (_: Exception) {
                // One future UI observer cannot interrupt directory delivery.
            }
        }
    }

    private fun parseProfileId(value: String): ProfileId = when (val result = ProfileId.parse(value)) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> error("Invalid internal debug profile id")
    }

    private fun requireDebugBuild() {
        check(org.kryptopass.android.BuildConfig.DEBUG && android.os.Build.VERSION.SDK_INT >= 28) { "Pairing lab requires debug Android API 28+" }
    }

    private data class Operation(
        val profileLoad: Boolean = false,
        @Volatile var maintenance: Boolean = false,
        val finished: AtomicBoolean = AtomicBoolean(false),
        val cancellation: PairingLabCancellation = PairingLabCancellation(),
        var terminalStatus: PairingLabUiStatus? = null,
        @Volatile var transport: DebugConnectableTransport? = null,
        @Volatile var pendingApproval: CompletableFuture<LocalDecision>? = null,
        @Volatile var uiApproval: CompletableFuture<LocalDecision>? = null,
    )

    private inner class DurableRecoveryAttempt(
        val deviceId: DeviceId,
        endpoint: RecoveryEndpoint,
        val manual: Boolean,
        val generation: Long,
    ) {
        val endpoint = AtomicReference(endpoint)
        val transport = AtomicReference<DebugWebRtcTransport?>(null)
        val noiseCancellation = AtomicReference<PairingLabCancellation?>(null)
        val signalRevisionAtStart = recoverySignal.snapshot().revision
        private val cancelled = AtomicBoolean(false)
        @Volatile
        var thread: Thread? = null

        fun isCancelled(): Boolean = cancelled.get()

        fun updateEndpoint(value: LanPeerEndpoint) {
            if (value.mode != DURABLE_MODE || value.deviceIdHint != deviceIdHex(deviceId) ||
                !DebugLanAddress.isAllowed(value.host) || value.port !in 1..65535
            ) {
                return
            }
            val lanEndpoint = RecoveryEndpoint(value.host, value.port, durableMode = true)
            while (true) {
                val current = endpoint.get()
                if (current.isInternetMode) {
                    return
                }
                if (endpoint.compareAndSet(current, lanEndpoint)) {
                    recoverySignal.signal()
                    return
                }
            }
        }

        fun waitUntil(
            retryAtNanos: Long,
            recoveryDeadlineNanos: Long,
            observedRevision: Long,
            requiresInternet: Boolean,
        ): DurableWaitResult {
            var currentRevision = observedRevision
            var nextTrustCheck = System.nanoTime() + TRUST_CHECK_INTERVAL_NANOS
            var offlineSince: Long? = null
            while (true) {
                if (cancelled.get() || closed.get() || operationIsBusyForDurable()) {
                    return DurableWaitResult.CANCELLED
                }
                var now = System.nanoTime()
                if (recoveryDeadlineNanos - now <= 0L) return DurableWaitResult.WINDOW_EXPIRED
                if (now - nextTrustCheck >= 0L) {
                    val idBytes = deviceId.copyBytes()
                    val trusted = try { durableTrustStillValid(idBytes) } finally { idBytes.fill(0) }
                    if (!trusted) return DurableWaitResult.TRUST_REVOKED
                    nextTrustCheck = now + TRUST_CHECK_INTERVAL_NANOS
                }

                val snapshot = recoverySignal.snapshot()
                val action = DebugRecoverySignal.decide(
                    snapshot = snapshot,
                    requiresInternet = requiresInternet,
                    mayContinue = !cancelled.get() && !closed.get() && !operationIsBusyForDurable(),
                )
                if (action == DebugRecoverySignal.Action.STOP) return DurableWaitResult.CANCELLED
                if (snapshot.revision != currentRevision) {
                    currentRevision = snapshot.revision
                    if (action == DebugRecoverySignal.Action.ATTEMPT) {
                        offlineSince?.let { recoveryLog("durable_backoff", "internet_restored", now - it) }
                        return DurableWaitResult.READY
                    }
                }
                if (action == DebugRecoverySignal.Action.WAIT_FOR_INTERNET && offlineSince == null) {
                    offlineSince = now
                    recoveryLog("durable_backoff", "internet_unavailable")
                }
                val retryRemaining = retryAtNanos - now
                val recoveryRemaining = recoveryDeadlineNanos - now
                if (action == DebugRecoverySignal.Action.ATTEMPT && retryRemaining <= 0L) {
                    return DurableWaitResult.READY
                }
                now = System.nanoTime()
                val waitRemaining = when (action) {
                    DebugRecoverySignal.Action.WAIT_FOR_INTERNET -> recoveryRemaining
                    DebugRecoverySignal.Action.ATTEMPT -> minOf(retryRemaining.coerceAtLeast(1L), recoveryRemaining)
                    DebugRecoverySignal.Action.STOP -> return DurableWaitResult.CANCELLED
                }
                val trustRemaining = (nextTrustCheck - now).coerceAtLeast(1L)
                when (recoverySignal.awaitChange(currentRevision, minOf(waitRemaining, trustRemaining)).outcome) {
                    DebugRecoverySignal.Outcome.CHANGED,
                    DebugRecoverySignal.Outcome.TIMED_OUT -> Unit
                    DebugRecoverySignal.Outcome.INTERRUPTED -> return DurableWaitResult.CANCELLED
                }
            }
        }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            noiseCancellation.get()?.cancel()
            transport.get()?.cancel()
            recoverySignal.signal()
            thread?.interrupt()
        }
    }

    companion object {
        private const val SESSION_TIMEOUT_MS = 120_000L
        private const val MAX_RESUME_CONNECT_MILLIS = 30_000L
        private const val SESSION_VERSION = 1
        private const val SESSION_IO_TIMEOUT_MS = 3_000L
        private const val HELLO_TIMEOUT_NANOS = 30_000_000_000L
        private const val TRUST_CHECK_INTERVAL_NANOS = 1_000_000_000L
        private const val RECEIVE_POLL_NANOS = 250_000_000L
        private const val MAX_RECEIVE_TIMEOUT_MILLIS = 250L
        private const val PING_INTERVAL_NANOS = 3_000_000_000L
        private const val PONG_TIMEOUT_NANOS = 6_000_000_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val CONTROL_RATE_WINDOW_NANOS = 1_000_000_000L
        private const val MAX_CONTROL_MESSAGES_PER_SECOND = 32
        private const val MAX_RECOVERY_ATTEMPTS = 5
        private const val MAX_DURABLE_DRAIN_SECONDS = 8L
        private const val DRAIN_POLL_MILLIS = 25L
        private const val MANUAL_DISCOVERY_TIMEOUT_MILLIS = 30_000L
        private const val MAX_AUTO_TRIED_ENDPOINT_KEYS = 1_024
        private const val CACHED_RECOVERY_SERVICE_NAME = "cached-durable-route"
        private const val DURABLE_MODE = DURABLE_RECOVERY_MODE
        private const val LOWER_HEX = "0123456789abcdef"
        private val LOWER_HEX_PATTERN = Regex("[0-9a-f]*")
        private val INTERNET_ROOM_ID = Regex("[0-9a-f]{64}")
        private const val INTERNET_ROOM_BYTES = 32
        private const val RECOVERY_WINDOW_MILLIS = 5 * 60_000L
        private const val RECOVERY_WINDOW_NANOS = 300_000_000_000L
        private const val STABLE_CONNECTION_RESET_NANOS = 30_000_000_000L
        private val RECOVERY_BACKOFF_MILLIS = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
    }
}

/** Strictly scoped destructive reset for instrumented tests only; never called from Activity. */
object DebugPairingTestReset {
    fun reset(context: Context, suffix: String = "default"): Boolean {
        if (!org.kryptopass.android.BuildConfig.DEBUG ||
            suffix.isEmpty() || suffix.length > 48 || suffix.any { it !in 'a'..'z' && it !in '0'..'9' && it != '-' }
        ) {
            return false
        }
        val profile = when (val parsed = ProfileId.parse(DebugPairingIdentityStore.TEST_PROFILE_PREFIX + suffix)) {
            is SecurityResult.Success -> parsed.value
            is SecurityResult.Failure -> return false
        }
        if (!DebugRecoveryMetadataStore(context, profile.value).clear()) return false
        val store = DebugPairingIdentityStore(context)
        val identityResult = store.resetInstrumentedTestProfile(profile)
        val trustReset = DebugTrustRepository.resetInstrumentedTest(context, profile)
        return identityResult is SecurityResult.Success && trustReset
    }
}
