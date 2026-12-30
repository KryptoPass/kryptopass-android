package org.kryptopass.connection

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceConnectionState
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDirectory
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.DeviceSnapshot
import org.kryptopass.devices.DeviceSubscription
import org.kryptopass.net.AndroidNetworkEyes
import org.kryptopass.net.AndroidNetworkNotices
import org.kryptopass.net.NetworkLook
import org.kryptopass.net.NetworkState
import org.kryptopass.net.Passes
import org.kryptopass.peers.AndroidIdentityFiles
import org.kryptopass.peers.AndroidIdentityKey
import org.kryptopass.peers.ConnectionInfo
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.Identities
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.peers.PairingState
import org.kryptopass.peers.TrustRepository
import org.kryptopass.peers.TrustStore
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.protocol.SasEmoji
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.sync.SyncSession
import org.kryptopass.transport.DurableRecoveryDiscovery
import org.kryptopass.transport.LanPeerEndpoint
import org.kryptopass.transport.LocalNetworkPermission
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.RecoverySignal

/**
 * What every part of the connection shares: the identity in use, the one operation that can run at a time, the one live
 * session and the lock that guards them. What it does is in its own file: [connect] and [inviteDevice] link,
 * [resumeConnections] and [reconnectDevice] get back, [forgetting] forgets.
 */
internal class Controller(
    context: Context,
    val keys: HeldKeys,
    /** The person compares the drawings of both devices. Nothing is trusted without their answer. */
    val askPerson: (List<SasEmoji>) -> CompletionStage<LocalDecision>,
    /** What is shown of each device; nothing here decides with it. */
    val cards: DeviceCards,
    /** What Android calls this phone. */
    val phoneName: () -> String,
    val choices: ConnectionChoices,
    openStore: (Context) -> AndroidVaultStore,
) : AutoCloseable {
    val appContext: Context = context.applicationContext
    val recoveryMetadata = RecoveryMetadataStore(appContext, PROFILE_NAME)
    val closed = AtomicBoolean(false)
    val shutdownCompletion = CompletableFuture<Unit>()
    // Which devices sync persists; trust is still checked on every use.
    val trustStore = TrustStore(trustFile(appContext))
    val identities = Identities(
        AndroidIdentityFiles(appContext), AndroidIdentityKey(appContext), trustStore::exists, { Log.i("KryptoPassPairing", it) },
    )
    val vaultSync = VaultSync(appContext, identities, keys, trustStore, openStore)
    private val forgettingScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val syncActivity = SyncActivity()
    val worker: ExecutorService = daemon("pairing-controller")
    val sessionWorker: ExecutorService = daemon("pairing-session")
    val durableRecoveryWorker: ExecutorService = daemon("pairing-durable-resume")
    val mainHandler = Handler(Looper.getMainLooper())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nextSessionGeneration = AtomicLong()

    /** Answers what a linked device asks for. Without it, this phone says that it does not answer. */
    @Volatile var approvals: Approvals? = null

    /** The icons of the vault. Without it, none are exchanged. */
    @Volatile var icons: IconExchange? = null

    /** The key that is being received, and the device that the person is waiting for it from. */
    val incomingKey = MutableStateFlow<IncomingKey?>(null)
    val awaitedKeySender = MutableStateFlow<DeviceId?>(null)
    val outgoingKey = MutableStateFlow(OutgoingKey())

    val status = MutableStateFlow(PairingStatus.LOADING_PROFILE)

    /** Null until the identity is loaded, and when there is none. */
    val devices = MutableStateFlow<DeviceSnapshot?>(null)

    /** How the identity and the trust were found the last time they were read. */
    val settledProfile = MutableStateFlow<PairingStatus?>(null)

    val operationLock = Any()
    var operation: Operation? = null
    var deviceDirectory: DeviceDirectory? = null
    var deviceDirectorySubscription: DeviceSubscription? = null
    var activeSession: SessionRuntime? = null
    var durableDiscovery: DurableRecoveryDiscovery? = null
    val recoverySignal = RecoverySignal()
    /** The one to try for each device, and all that were found: another may be the good one. */
    val durableEndpoints = LinkedHashMap<String, LanPeerEndpoint>()
    var offeredEndpoints: List<LanPeerEndpoint> = emptyList()
    val endpointDoubts = EndpointDoubts()
    val pendingManualReconnectIds = LinkedHashSet<String>()
    val pendingManualGenerations = LinkedHashMap<String, Long>()
    val manualReconnectTimeouts = LinkedHashMap<String, Runnable>()
    val blockedDurablePeerIds = LinkedHashSet<String>()
    val syncBindings = ConcurrentHashMap<DeviceId, SyncBinding>()
    /** Sync version the connected peer announced in this session; absent while not connected. */
    val remoteSyncVersions = ConcurrentHashMap<DeviceId, Int>()
    val lastRetryNanos = ConcurrentHashMap<DeviceId, Long>()
    val syncProgressByPeer = ConcurrentHashMap<DeviceId, SyncSession.Progress>()
    val autoTriedEndpointKeys = LinkedHashSet<String>()
    var durableAttempt: DurableRecoveryAttempt? = null
    var resumeRequested = false
    @Volatile var profileReady = false

    /** For the person, about the last manual reconnect that could not start. */
    @Volatile var lastReconnectFailure: Reason? = null
    @Volatile var hostingForeground = false
    @Volatile var hostingKeepAlive = false

    var observedNetworkPrivacyGeneration: Long? = null
    val hosting: DeviceHosting by lazy {
        DeviceHosting(appContext, passes, ::relayOrigin, HostedRoomStore(appContext, PROFILE_NAME), hostingGuests())
    }
    val forgetting = Forgetting(
        IdentityLeaving(trustStore, identities) { refreshDeviceDirectory(it) },
        listOf(
            PassphraseForgetting { approvals }, RoomForgetting { hosting }, SyncForgetting(vaultSync),
            RouteForgetting(recoveryMetadata), CardForgetting(cards),
        ),
        ControllerSessionEnd(this), forgettingScope, { Log.w("KryptoPassPairing", it) },
    )

    /** Nothing is allowed until the network is looked at. */
    val network = MutableStateFlow(NetworkState<NetworkLook>(rules = null, verdict = null, edition = 0, way = null))
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    // The last ones: the watch can call back while it is being made.
    val networkWatch = NetworkWatch(
        { choices.current()?.rules }, AndroidNetworkEyes(connectivity), AndroidNetworkNotices(connectivity),
        ::onNetworkPrivacyChanged,
    )
    val passes = Passes(networkWatch.gate, LocalNetworkPermission.of(appContext))

    /** The signalling server of this phone, asked every time because the person can change it. Null: none that can be used. */
    fun relayOrigin(): String? = choices.current()?.server

    init {
        // The first notice brings the first look, away from the main thread.
        scope.launch(Dispatchers.IO) { networkWatch.watch() }
        refreshProfileState()
    }

    fun connectionInfo(deviceId: DeviceId): ConnectionInfo? =
        synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } }?.connectionInfo()

    fun refreshProfileState() {
        if (synchronized(operationLock) { activeSession != null }) return
        val op = beginBusyOperation(profileLoad = true) ?: return
        postOperationStatus(op, PairingStatus.LOADING_PROFILE)
        worker.execute {
            try {
                var status = settledProfileStatus()
                if (status == PairingStatus.PROFILE_READY) status = afterForgetting()
                if (!profileReady) synchronized(operationLock) { resumeRequested = false }
                finishOperation(op, status)
            } catch (_: Exception) {
                profileReady = false
                settledProfile.value = PairingStatus.PROFILE_ERROR
                synchronized(operationLock) { resumeRequested = false }
                finishOperation(op, PairingStatus.PROFILE_ERROR)
            } finally {
                clearOperation(op)
            }
        }
    }

    /** What was being forgotten is ended first. With a list that cannot be read, nobody is looked for. */
    private fun afterForgetting(): PairingStatus = try {
        finishForgetting()
        PairingStatus.PROFILE_READY
    } catch (_: TrustStoreException) {
        profileReady = false
        settledProfile.value = PairingStatus.TRUST_ERROR
        PairingStatus.TRUST_ERROR
    }

    /** Reads the profile's real state from disk and updates [profileReady]; never creates anything. */
    fun settledProfileStatus(): PairingStatus {
        val status = try {
            when (val own = identities.read()) {
                OwnIdentity.None -> PairingStatus.NO_PROFILE
                is OwnIdentity.Ready -> own.identity.use { prepareTrust(it) }
                OwnIdentity.Damaged, OwnIdentity.Newer, OwnIdentity.Unavailable -> PairingStatus.PROFILE_ERROR
            }
        } catch (error: Exception) {
            Log.w("KryptoPassPairing", "Profile status read failed reason=${error.javaClass.simpleName}")
            PairingStatus.PROFILE_ERROR
        }
        profileReady = status == PairingStatus.PROFILE_READY
        settledProfile.value = status
        return status
    }

    fun publishDevices(directory: DeviceDirectory, snapshot: DeviceSnapshot) = synchronized(operationLock) {
        if (deviceDirectory !== directory) return@synchronized
        if (snapshot.revision >= (devices.value?.revision ?: -1L)) devices.value = snapshot
    }

    /**
     * Makes an authenticated session the current one. Its peer has to be the one that is stored as trusted.
     * @param byPerson the person linked it or read its code here, which ends whatever had it stopped.
     */
    fun installSession(
        op: Operation?,
        session: EstablishedSession,
        trust: TrustRepository,
        recoveryHost: String?,
        authenticatedEndpoint: RecoveryEndpoint? = null,
        recoveryGeneration: Long? = null,
        recoveryAttempt: DurableRecoveryAttempt? = null,
        byPerson: Boolean = false,
    ): Boolean {
        ensurePersistedTrustMatches(trust, session.peer)
        val directory = refreshDeviceDirectory(trust)
        val peerId = session.peer.deviceId()
        try {
            if (op == null && (recoveryAttempt == null || recoveryGeneration == null)) {
                throw PairingException(PairingErrorCode.PROTOCOL)
            }
            if (recoveryAttempt != null) {
                val expectedId = recoveryAttempt.deviceId.copyBytes()
                try {
                    if (!MessageDigest.isEqual(expectedId, peerId)) {
                        throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
                    }
                } finally {
                    expectedId.fill(0)
                }
            }
            val generation = recoveryGeneration ?: nextGeneration()
            if (generation <= 0L) throw PairingException(PairingErrorCode.PROTOCOL)
            if (recoveryGeneration == null && !directory.beginSession(peerId, generation)) {
                throw PairingException(PairingErrorCode.TRUST_FAILURE)
            }
            val runtime = SessionRuntime(
                this,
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
                val peerHex = deviceIdHex(runtime.deviceId)
                val operationAccepted = op?.let {
                    operation === it && !it.finished.get() && (byPerson || peerHex !in blockedDurablePeerIds)
                } ?: run {
                    operation == null && durableAttempt === recoveryAttempt &&
                        recoveryAttempt?.isCancelled() == false && activeSession == null && !recoveryBlocked
                }
                if (!operationAccepted || closed.get()) {
                    false
                } else {
                    previous = activeSession
                    activeSession = runtime
                    if (byPerson) blockedDurablePeerIds.remove(peerHex)
                    op?.transport = null // the established session now owns the connected carrier
                    op?.peer = runtime.deviceId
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
                throw PairingException(PairingErrorCode.TRANSPORT)
            }
            return true
        } finally {
            peerId.fill(0)
        }
    }

    fun nextGeneration(): Long = nextSessionGeneration.incrementAndGet()

    // One operation at a time

    fun beginBusyOperation(
        profileLoad: Boolean = false,
        onEnd: ((PairingStatus, DeviceId?) -> Unit)? = null,
    ): Operation? = synchronized(operationLock) {
        if (closed.get() || operation != null) return@synchronized null
        Operation(profileLoad = profileLoad, onEnd = onEnd).also { operation = it }
    }

    fun finishOperation(op: Operation, status: PairingStatus) {
        synchronized(operationLock) {
            if (op.finished.compareAndSet(false, true)) op.terminalStatus = status
        }
    }

    fun clearOperation(expected: Operation) {
        var startResume = false
        synchronized(operationLock) {
            if (operation === expected) {
                operation = null
                postStatus(expected.terminalStatus ?: PairingStatus.FAILED)
                startResume = resumeRequested && profileReady && !closed.get()
                if (!profileReady) resumeRequested = false
            }
        }
        expected.onEnd?.invoke(expected.terminalStatus ?: PairingStatus.FAILED, expected.peer)
        if (startResume) {
            startDurableRecoveryDiscovery()
            startCachedAutomaticResumes()
        }
    }

    fun requireActive(op: Operation) {
        if (closed.get() || op.finished.get() || op.cancellation.isCancelled) {
            throw PairingException(PairingErrorCode.CANCELLED)
        }
    }

    fun postOperationStatus(op: Operation, status: PairingStatus) {
        synchronized(operationLock) {
            if (operation === op && !op.finished.get()) postStatus(status)
        }
    }

    fun onState(op: Operation, state: PairingState) {
        val status = when (state) {
            PairingState.IDLE, PairingState.INVITATION_READY -> PairingStatus.CONNECTING
            PairingState.CONNECTING -> PairingStatus.CONNECTING
            PairingState.NOISE_HANDSHAKE -> PairingStatus.HANDSHAKE
            PairingState.IDENTITY_BINDING -> PairingStatus.VERIFYING_IDENTITY
            PairingState.AWAITING_LOCAL_APPROVAL -> PairingStatus.AWAITING_SAS
            PairingState.CONFIRMATION_EXCHANGE -> PairingStatus.CONFIRMING
            PairingState.PERSISTING_TRUST -> PairingStatus.SAVING_TRUST
            // Publish terminal states only after the worker has released its resources.
            else -> return
        }
        postOperationStatus(op, status)
    }

    fun statusFor(code: PairingErrorCode): PairingStatus = when (code) {
        PairingErrorCode.TRUST_FAILURE -> PairingStatus.TRUST_ERROR
        PairingErrorCode.EXPIRED -> PairingStatus.EXPIRED
        PairingErrorCode.CANCELLED -> PairingStatus.CANCELLED
        PairingErrorCode.REJECTED -> PairingStatus.REJECTED
        PairingErrorCode.TIMEOUT -> PairingStatus.TIMED_OUT
        else -> PairingStatus.FAILED
    }

    fun postStatus(value: PairingStatus) {
        if (value == PairingStatus.CONNECTION_ERROR || value == PairingStatus.FAILED) {
            // Several paths end in the same state; the caller's site tells them apart.
            val site = Throwable().stackTrace.getOrNull(1)
            Log.i("KryptoPassPairing", "Device state: ${value.name} at=${site?.methodName}:${site?.lineNumber}")
        } else {
            Log.i("KryptoPassPairing", "Device state: ${value.name}")
        }
        if (!closed.get()) status.value = value
    }

    fun recoveryLog(phase: String, reason: String, durationNanos: Long? = null) {
        val duration = durationNanos?.let {
            " duration_ms=${TimeUnit.NANOSECONDS.toMillis(it).coerceAtLeast(0L)}"
        }.orEmpty()
        Log.i("KryptoPassRecovery", "phase=$phase reason=$reason$duration")
    }

    override fun close() {
        val closingSession = synchronized(operationLock) {
            if (!closed.compareAndSet(false, true)) return
            activeSession
        }
        hosting.setActive(false)
        syncBindings.clear()
        syncProgressByPeer.clear()
        stop(PairingStatus.CLOSED, SessionCloseReason.APP_CLOSING)
        closingSession?.requestDisconnect(SessionCloseReason.APP_CLOSING)
        scope.cancel()
        // What was being forgotten stays noted, and the next start ends it.
        forgettingScope.cancel()
        synchronized(operationLock) {
            networkWatch.close()
            durableDiscovery?.close()
            durableDiscovery = null
            manualReconnectTimeouts.keys.toList().forEach(::cancelManualReconnectTimeoutLocked)
            pendingManualReconnectIds.clear()
            pendingManualGenerations.clear()
        }
        worker.shutdownNow()
        durableRecoveryWorker.shutdownNow()
        sessionWorker.execute {
            try {
                val workerStopped = worker.awaitTermination(8, TimeUnit.SECONDS)
                val recoveryStopped = durableRecoveryWorker.awaitTermination(8, TimeUnit.SECONDS)
                check(workerStopped && recoveryStopped) { "pairing_shutdown_incomplete" }
                syncBindings.clear()
                syncProgressByPeer.clear()
                vaultSync.close()
                shutdownCompletion.complete(Unit)
            } catch (failure: Exception) {
                recoveryLog("shutdown", "drain_failed")
                shutdownCompletion.completeExceptionally(failure)
            }
        }
        sessionWorker.shutdown()
    }

    private fun daemon(name: String): ExecutorService =
        Executors.newSingleThreadExecutor { command -> Thread(command, name).apply { isDaemon = true } }
}
