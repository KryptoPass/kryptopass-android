package org.kryptopass.android.pairing


import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.biometric.BiometricManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okio.ByteString
import org.kryptopass.android.sync.DebugSyncLedgerBinding
import org.kryptopass.android.sync.syncPublicIdentity
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.ui.SyntheticKeyTransferPhase
import org.kryptopass.android.ui.SyntheticKeyTransferSnapshot
import org.kryptopass.android.ui.SyntheticKeyTransferAvailability
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.storage.OpenPgpKeyStoreProfile
import org.kryptopass.android.vault.storage.OpenPgpKeyRing
import org.kryptopass.android.ui.DeviceInvitationPreview
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import org.kryptopass.android.ui.DeviceNetworkPrivacyState
import org.kryptopass.android.ui.DeviceNetworkBlockReason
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
import org.kryptopass.protocol.v1.VaultKeys
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.sync.SyncSession
import org.kryptopass.sync.SyncSessionFailure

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
    TURN_UNAVAILABLE,
    CLOSING,
    CLOSED,
}

/** Local TURN configuration failure, without exposing broker responses or credentials. */
private class DebugTurnUnavailableException : Exception()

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
    private val shutdownCompletion = CompletableFuture<Unit>()
    private val syntheticSyncVault = org.kryptopass.android.sync.DebugSyntheticSyncVault(appContext, profileId)
    // A process owner never inherits authorization left by an earlier owner or crash.
    private val syntheticSyncReady = runCatching { syntheticSyncVault.resetOptIns() }.isSuccess
    // The user's vault opt-in persists per Desktop; trust is still checked on every use.
    private val vaultSync = org.kryptopass.android.sync.DebugVaultSync(appContext, profileId) { defaultHeldFingerprint() }
    private val sessionWorker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-session").apply { isDaemon = true }
    }
    private val durableRecoveryWorker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-durable-resume").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusRevision = AtomicLong()
    private val nextSessionGeneration = AtomicLong()
    private val syntheticTransferManifest by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        if (instrumentedTestMode) null else DebugSyntheticFixtureManifest.load(appContext)
    }
    private val syntheticTransferScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val syntheticTransferObservers = java.util.concurrent.CopyOnWriteArrayList<(SyntheticKeyTransferSnapshot?) -> Unit>()
    private val syntheticTransferSnapshot = AtomicReference<SyntheticKeyTransferSnapshot?>(null)
    @Volatile
    private var syntheticUiForeground = false

    fun syntheticKeyTransferAvailability(): SyntheticKeyTransferAvailability {
        if (instrumentedTestMode) {
            return SyntheticKeyTransferAvailability(false, "La transferencia sintética no está disponible en perfiles de instrumentación.")
        }
        if (Build.VERSION.SDK_INT < 28) {
            return SyntheticKeyTransferAvailability(false, "Se requiere Android 9 o posterior para el almacén protegido.")
        }
        if (syntheticTransferManifest == null) {
            return SyntheticKeyTransferAvailability(false, "La fixture sintética no está preparada en esta build de pruebas.")
        }
        when (BiometricManager.from(appContext).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> Unit
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                return SyntheticKeyTransferAvailability(false, "Configura biometría fuerte para recibir la clave sintética de prueba.")
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                return SyntheticKeyTransferAvailability(false, "El dispositivo no tiene hardware biométrico fuerte compatible.")
            else -> return SyntheticKeyTransferAvailability(false, "El hardware biométrico fuerte no está disponible.")
        }
        return when (val stored = OpenPgpKeyRing(
            appContext,
            profile = OpenPgpKeyStoreProfile.SYNTHETIC_DEBUG,
        ).readIdentities()) {
            is SecurityResult.Success -> if (stored.value.isEmpty()) {
                SyntheticKeyTransferAvailability(true, null)
            } else {
                SyntheticKeyTransferAvailability(false, "El almacén aislado de pruebas ya contiene una identidad; no se reemplazará.")
            }
            is SecurityResult.Failure -> SyntheticKeyTransferAvailability(
                false,
                "El almacén aislado de pruebas no está disponible o contiene datos incoherentes.",
            )
        }
    }

    /**
     * A receiver exists when either offer could be stored: the synthetic fixture in its isolated
     * store, or the vault identity in the normal store while that store is still empty. The offer
     * itself is refused later, before any secret byte, if its target store cannot take it.
     */
    /** The phone can offer its vault identity to Desktop once it stores one (debug builds). */
    private fun canSendVaultKey(): Boolean {
        if (instrumentedTestMode || Build.VERSION.SDK_INT < 28) return false
        val stored = OpenPgpKeyRing(appContext, profile = OpenPgpKeyStoreProfile.NORMAL).readIdentities()
        return stored is SecurityResult.Success && stored.value.isNotEmpty()
    }

    /** Fingerprints (hex) of every private identity held here, in stored order; empty when none or unreadable. */
    private fun heldFingerprintStrings(): List<String> {
        if (instrumentedTestMode || Build.VERSION.SDK_INT < 28) return emptyList()
        val stored = OpenPgpKeyRing(appContext, profile = OpenPgpKeyStoreProfile.NORMAL).readIdentities()
        return (stored as? SecurityResult.Success)?.value?.map { it.fingerprint }.orEmpty()
    }

    /** The key for new entries; Sync only announces it as "a held key" and never relies on it. */
    private fun defaultHeldFingerprint(): String? =
        org.kryptopass.android.vault.DefaultKeyPreference.resolve(appContext, heldFingerprintStrings())

    /**
     * Raw fingerprints of every private identity held here, the default key first. The order is
     * irrelevant for Sync: Desktop only reads the set. Empty means this phone holds no key.
     */
    private fun heldPrivateKeyFingerprints(): List<ByteString> {
        val held = heldFingerprintStrings()
        val default = org.kryptopass.android.vault.DefaultKeyPreference.resolve(appContext, held)
        val ordered = listOfNotNull(default) + held.filter { it != default }
        val result = ArrayList<ByteString>(ordered.size)
        for (hex in ordered) {
            if (hex.length != 40 && hex.length != 64) return emptyList()
            val bytes = ByteArray(hex.length / 2) {
                val high = Character.digit(hex[it * 2], 16)
                val low = Character.digit(hex[it * 2 + 1], 16)
                if (high < 0 || low < 0) return emptyList()
                ((high shl 4) or low).toByte()
            }
            if (bytes.all { it == 0.toByte() }) return emptyList()
            result += ByteString.of(*bytes)
        }
        return result.take(MAX_VAULT_KEYS)
    }

    private fun keyTransferReceiverReady(): Boolean {
        if (syntheticKeyTransferAvailability().ready) return true
        if (instrumentedTestMode || Build.VERSION.SDK_INT < 28) return false
        if (BiometricManager.from(appContext).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) !=
            BiometricManager.BIOMETRIC_SUCCESS
        ) return false
        // The phone can take another identity until the limit is reached; duplicates are refused per offer.
        val stored = OpenPgpKeyRing(appContext, profile = OpenPgpKeyStoreProfile.NORMAL).readIdentities()
        return stored is SecurityResult.Success && stored.value.size < OpenPgpKeyRing.MAX_IDENTITIES
    }
    private val operationLock = Any()
    private val networkPrivacyObservers = java.util.concurrent.CopyOnWriteArrayList<(DeviceNetworkPrivacyState) -> Unit>()
    private val networkPrivacy = DebugNetworkPrivacyController(appContext, ::onNetworkPrivacyChanged)
    private var operation: Operation? = null
    private var deviceDirectory: DeviceDirectory? = null
    private var deviceDirectorySubscription: DeviceSubscription? = null
    private var activeSession: SessionRuntime? = null
    private var durableDiscovery: DebugDurableRecoveryDiscovery? = null
    private val recoverySignal = DebugRecoverySignal()
    private val durableEndpoints = LinkedHashMap<String, LanPeerEndpoint>()
    private val pendingManualReconnectIds = LinkedHashSet<String>()
    private val pendingManualGenerations = LinkedHashMap<String, Long>()
    private val manualReconnectTimeouts = LinkedHashMap<String, Runnable>()
    private val blockedDurablePeerIds = LinkedHashSet<String>()
    private val syncLedgerBindings = ConcurrentHashMap<DeviceId, DebugSyncLedgerBinding>()
    /** Vault ID a trusted Desktop announced that differs from the binding; applied only after a tap. */
    /** Sync version the connected Desktop announced in this session; absent while not connected. */
    private val remoteSyncVersions = ConcurrentHashMap<DeviceId, Int>()
    /** Peers already auto-renegotiated once while pending; cleared when the wait ends or Sync is toggled. */
    private val autoRenegotiated = ConcurrentHashMap.newKeySet<DeviceId>()
    private val lastRetryNanos = ConcurrentHashMap<DeviceId, Long>()
    private val loggedPhases = ConcurrentHashMap<DeviceId, String>()
    private val vaultChangeOffers = ConcurrentHashMap<DeviceId, ByteString>()
    private val syncProgressByPeer = ConcurrentHashMap<DeviceId, SyncSession.Progress>()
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

    private val vaultKeySender = object : org.kryptopass.android.sync.KeyTransferToDesktop.Sender {
        override fun start(fingerprint: String, protectedKey: ByteArray, certificate: ByteArray): String? {
            val runtime = synchronized(operationLock) { activeSession }
                ?: return "Conecta primero con Desktop."
            if (!runtime.keySenderEnabled) {
                android.util.Log.w("KryptoPassKeySend", "Key send refused: Desktop did not negotiate version 3")
                return "Este Desktop no acepta claves desde el teléfono. Actualízalo."
            }
            if (fingerprint.length != 40) return "Solo se pueden enviar claves OpenPGP v4."
            val challenge = ByteArray(32).also(SecureRandom()::nextBytes)
            return try {
                val encrypted = org.kryptopass.openpgp.OpenPgpEngine().encrypt(challenge, certificate, fingerprint)
                val challengeSha = java.security.MessageDigest.getInstance("SHA-256").digest(challenge)
                val fingerprint20 = ByteArray(20) { fingerprint.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                val transferId = ByteArray(16).also(SecureRandom()::nextBytes)
                org.kryptopass.android.sync.KeyTransferToDesktop.publish(
                    org.kryptopass.android.sync.KeyTransferToDesktop.State(org.kryptopass.android.sync.KeyTransferToDesktop.Phase.PREPARING),
                )
                if (runtime.keySender.start(fingerprint20, protectedKey, encrypted, challengeSha, transferId)) null
                else "Ya hay una transferencia de clave en curso."
            } catch (failure: Exception) {
                android.util.Log.w("KryptoPassKeySend", "Key send preparation failed error=${failure.javaClass.simpleName}")
                "No se pudo preparar el envío de la clave."
            } finally {
                challenge.fill(0)
            }
        }

        override fun cancel() {
            synchronized(operationLock) { activeSession }?.keySender?.cancel()
        }
    }

    init {
        org.kryptopass.android.sync.KeyTransferToDesktop.sender = vaultKeySender
        requireDebugBuild()
        refreshProfileState()
    }

    /** Current immutable authorized-device snapshot, or null until the debug profile is loaded. */
    fun devicesSnapshot(): DeviceSnapshot? = synchronized(operationLock) { deviceDirectory?.snapshot() }

    fun networkPrivacyState(): DeviceNetworkPrivacyState = networkPrivacy.currentState()

    fun updateNetworkPrivacy(settings: DeviceNetworkPrivacySettings): Boolean = networkPrivacy.updateSettings(settings)

    fun observeNetworkPrivacy(observer: (DeviceNetworkPrivacyState) -> Unit): AutoCloseable {
        networkPrivacyObservers += observer
        observer(networkPrivacy.currentState())
        startInternetNetworkMonitor()
        return AutoCloseable { networkPrivacyObservers.remove(observer) }
    }

    fun isLanAllowedByPolicy(): Boolean = networkPrivacy.isLanAllowed()

    private var observedNetworkPrivacyGeneration: Long? = null

    private fun onNetworkPrivacyChanged(state: DeviceNetworkPrivacyState) {
        // Keep the block reason observable without addresses, SSIDs, peer ids or SDP.
        android.util.Log.i(
            "KryptoPassRecovery",
            "phase=network_policy reason=${state.blockReason.name} route=${state.route.name}" +
                " generation=${state.generation} internet=${state.internetAllowed} lan=${state.lanAllowed}",
        )
        val previousGeneration = synchronized(operationLock) {
            val previous = observedNetworkPrivacyGeneration
            observedNetworkPrivacyGeneration = state.generation
            previous
        }
        internetAvailable = state.internetAllowed
        recoverySignal.publishNetworkEvent(state.internetAllowed)
        networkPrivacyObservers.forEach { observer -> runCatching { observer(state) } }
        if (previousGeneration == null) return // Initial snapshot establishes the baseline.

        var op: Operation? = null
        var runtime: SessionRuntime? = null
        var attempt: DurableRecoveryAttempt? = null
        var discovery: DebugDurableRecoveryDiscovery? = null
        synchronized(operationLock) {
            if (state.generation == previousGeneration) return
            // Loading local identity/trust and explicit cleanup do not use the network.
            // Cancelling them on a route callback can leave startup without a loaded profile.
            op = operation?.takeUnless { it.profileLoad || it.maintenance }
            op?.let {
                it.finished.set(true)
                it.terminalStatus = PairingLabUiStatus.CONNECTION_ERROR
            }
            runtime = activeSession
            attempt = durableAttempt
            discovery = durableDiscovery
            durableDiscovery = null
            durableEndpoints.clear()
            recoverySignal.signal()
        }
        op?.cancellation?.cancel()
        op?.pendingApproval?.complete(LocalDecision.CANCEL)
        op?.uiApproval?.complete(LocalDecision.CANCEL)
        op?.transport?.cancel()
        attempt?.cancel()
        // Closing instead of recovering over the old route preserves the user's persisted
        // preference and forces every later attempt through a fresh policy capture.
        runtime?.requestDisconnect(SessionCloseReason.APP_CLOSING)
        discovery?.close()
        // Report an error only when the route change actually interrupted something.
        if (op != null || runtime != null || attempt != null) postStatus(PairingLabUiStatus.CONNECTION_ERROR)
        synchronized(operationLock) { autoTriedEndpointKeys.clear() }
        if (!closed.get()) {
            mainHandler.postDelayed({ if (!closed.get()) resumeConnections() }, 250L)
        }
    }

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
            val cachedRoutes = try {
                if (localId == null) null to null else {
                    recoveryMetadata.find(deviceId, localId) to recoveryMetadata.findInternet(deviceId, localId)
                }
            } finally { localId?.fill(0) }
            val cachedRoute = cachedRoutes.first
            val internetRoute = cachedRoutes.second?.toRecoveryEndpoint(allowDisabled = true)
            val netState = networkPrivacy.currentState()
            val selectedEndpoint = (endpoint ?: cachedRoute?.toLanPeerEndpoint(allowDisabled = true))
                ?.takeIf { networkPrivacy.captureLan(it.host) != null }
            val selection = DebugRecoveryRoutePolicy.select(
                cachedInternet = internetRoute != null,
                lanAvailable = selectedEndpoint != null && hasLanPermission(),
                lanAllowed = netState.lanAllowed, internetAllowed = netState.internetAllowed,
                relayOnly = netState.settings.relayOnly,
            )
            if (selection == DebugRecoveryRoutePolicy.Selection.INTERNET && internetRoute != null) {
                if (!startRecoveryReconnect(deviceId, internetRoute, manual = true)) {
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
            if (selection == DebugRecoveryRoutePolicy.Selection.LAN && selectedEndpoint != null) {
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
        if (closed.get() || instrumentedTestMode || !profileReady || !hasLanPermission() ||
            !networkPrivacy.isLanAllowed() || networkPrivacy.currentState().settings.relayOnly) return false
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
        networkPrivacy.start()
        val available = networkPrivacy.currentState().internetAllowed
        internetAvailable = available
        recoveryLog("network", if (available) "available" else "offline", 0L)
    }

    private fun onDurableEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
        val state = networkPrivacy.currentState()
        val valid = if (state.lanAllowed && !state.settings.relayOnly && hasLanPermission()) {
            DebugRecoveryEndpointSelection.selectByDeviceId(endpoints.filter {
                networkPrivacy.captureLan(it.host) != null
            })
        } else emptyMap()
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
            // Discovery selects a transport only; the saved peer identity must still pass Noise.
            if (!DebugRecoveryRoutePolicy.preferLan(
                    cachedInternet = cachedRoute?.relayOrigin != null,
                    lanAvailable = true, lanAllowed = state.lanAllowed,
                    relayOnly = state.settings.relayOnly,
                )) return@forEach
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
                val internet = recoveryMetadata.findInternet(id, localId)?.toRecoveryEndpoint(false)
                val lan = (synchronized(operationLock) { durableEndpoints[idHex] }
                    ?: route.toLanPeerEndpoint(allowDisabled = false))
                    ?.takeIf { networkPrivacy.captureLan(it.host) != null }
                val netState = networkPrivacy.currentState()
                val lanNotTried = lan != null && synchronized(operationLock) {
                    autoEndpointKey(idHex, lan) !in autoTriedEndpointKeys
                }
                when (DebugRecoveryRoutePolicy.select(
                    cachedInternet = internet != null,
                    lanAvailable = lanNotTried && hasLanPermission(),
                    lanAllowed = netState.lanAllowed, internetAllowed = netState.internetAllowed,
                    relayOnly = netState.settings.relayOnly,
                )) {
                    DebugRecoveryRoutePolicy.Selection.LAN -> startDurableReconnect(
                        id, checkNotNull(lan), manual = false, autoEndpointKey = autoEndpointKey(idHex, checkNotNull(lan)),
                    )
                    DebugRecoveryRoutePolicy.Selection.INTERNET -> startRecoveryReconnect(
                        id, checkNotNull(internet), manual = false, autoEndpointKey = autoEndpointKey(idHex, checkNotNull(internet)),
                    )
                    DebugRecoveryRoutePolicy.Selection.NONE -> Unit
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
            val state = networkPrivacy.currentState()
            if (endpoint.isInternetMode && !state.internetAllowed ||
                !endpoint.isInternetMode && (!state.lanAllowed || state.settings.relayOnly)) return false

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
                var failure: String? = null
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

                    ensureEndpointPolicy(endpoint)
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
                    if (!endpoint.isInternetMode) prepareLanPolicy(transport, endpoint.host)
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
                    failure = "transport_${error.error.name}"
                    when (error.error) {
                        PairingLabTransportError.CANCELLED -> {
                            finalReason = DeviceDisconnectReason.CANCELLED
                            if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) break
                        }
                        else -> finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                    }
                } catch (error: PairingLabException) {
                    failure = "pairing_${error.code.name}"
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
                    failure = "trust_store"
                    fatalReason = DeviceDisconnectReason.TRUST_REVOKED
                    finalReason = DeviceDisconnectReason.TRUST_REVOKED
                    break
                } catch (error: Exception) {
                    failure = error.javaClass.simpleName
                    // Unexpected failures carry static messages; the trace shows which check failed.
                    android.util.Log.w("KryptoPassRecovery", "phase=durable_attempt unexpected failure", error)
                    finalReason = if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) {
                        DeviceDisconnectReason.CANCELLED
                    } else {
                        DeviceDisconnectReason.TRANSPORT_ERROR
                    }
                    if (finalReason == DeviceDisconnectReason.CANCELLED) break
                } finally {
                    // Route kind, port and error class only: no address, identity or exception text.
                    android.util.Log.i(
                        "KryptoPassRecovery",
                        "phase=durable_attempt_detail route=${if (endpoint?.isInternetMode == true) "internet" else "lan"}" +
                            " port=${endpoint?.port ?: 0} durable=${endpoint?.durableMode == true}" +
                            " failure=${failure ?: "none"}",
                    )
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

    private fun ensureEndpointPolicy(endpoint: RecoveryEndpoint) {
        val state = networkPrivacy.currentState()
        if (endpoint.isInternetMode && !state.internetAllowed ||
            !endpoint.isInternetMode && (!state.lanAllowed || state.settings.relayOnly)) {
            throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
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

    fun observeSyntheticKeyTransfer(observer: (SyntheticKeyTransferSnapshot?) -> Unit): AutoCloseable {
        syntheticTransferObservers += observer
        val initial = syntheticTransferSnapshot.get()
        mainHandler.post {
            if (!closed.get() && syntheticTransferObservers.contains(observer)) {
                runCatching { observer(initial) }
            }
        }
        return AutoCloseable {
            if (syntheticTransferObservers.remove(observer) && syntheticTransferObservers.isEmpty()) {
                currentSyntheticTransfer()?.second?.cancelForBackground()
            }
        }
    }

    fun setSyntheticKeyTransferForeground(foreground: Boolean) {
        syntheticUiForeground = foreground
        if (!foreground) cancelSyntheticKeyTransferForBackground()
    }

    fun decideSyntheticKeyTransfer(transferId: String, accept: Boolean): Boolean =
        currentSyntheticTransfer()?.second?.decide(transferId, accept) == true

    fun importSyntheticKeyTransfer(
        transferId: String,
        passphrase: CharArray,
        authenticate: AuthenticateVault,
    ) {
        val transfer = currentSyntheticTransfer()?.second
        if (transfer == null) {
            passphrase.fill('\u0000')
            return
        }
        transfer.import(transferId, passphrase, authenticate)
    }

    fun cancelSyntheticKeyTransfer(transferId: String) {
        currentSyntheticTransfer()?.second?.cancel(transferId)
    }

    fun cancelSyntheticKeyTransferForBackground() {
        syntheticUiForeground = false
        currentSyntheticTransfer()?.second?.cancelForBackground()
    }

    private fun canApproveSyntheticKeyTransfer(): Boolean =
        syntheticUiForeground && syntheticTransferObservers.isNotEmpty()

    private fun currentSyntheticTransfer(): Pair<SessionRuntime, DebugSyntheticKeyTransfer>? =
        synchronized(operationLock) {
            val runtime = activeSession ?: return@synchronized null
            val transfer = runtime.syntheticKeyTransfer ?: return@synchronized null
            if (!runtime.ownsSyntheticKeyTransfer(transfer)) return@synchronized null
            runtime to transfer
        }

    private fun publishSyntheticTransfer(
        runtime: SessionRuntime,
        transfer: DebugSyntheticKeyTransfer,
        snapshot: SyntheticKeyTransferSnapshot?,
    ) {
        val accepted = synchronized(operationLock) {
            if (activeSession !== runtime || runtime.generation <= 0L ||
                !runtime.ownsSyntheticKeyTransfer(transfer)
            ) false else {
                syntheticTransferSnapshot.set(snapshot)
                true
            }
        }
        if (!accepted) return
        mainHandler.post {
            if (!closed.get() && synchronized(operationLock) {
                    activeSession === runtime && runtime.ownsSyntheticKeyTransfer(transfer)
                }
            ) {
                syntheticTransferObservers.forEach { observer -> runCatching { observer(snapshot) } }
            }
        }
    }

    private fun clearSyntheticTransferFor(runtime: SessionRuntime) {
        val accepted = synchronized(operationLock) {
            if (activeSession !== runtime) false else {
                syntheticTransferSnapshot.set(null)
                true
            }
        }
        if (!accepted) return
        mainHandler.post {
            if (!closed.get() && synchronized(operationLock) { activeSession === runtime }) {
                syntheticTransferObservers.forEach { observer -> runCatching { observer(null) } }
            }
        }
    }

    /** Returns the current sustained-session handle for a future framework-owned control surface. */
    fun sessionHandle(): SessionHandle? = synchronized(operationLock) { activeSession?.handle }

    fun connectionInfo(deviceId: DeviceId): org.kryptopass.pairinglab.LabConnectionInfo? {
        val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } } ?: return null
        return runtime.connectionInfo()
    }

    /** Binds Sync v1 explicitly to one already authenticated peer and an existing ledger. */
    fun bindSyncLedger(deviceId: DeviceId, binding: DebugSyncLedgerBinding): Boolean {
        synchronized(operationLock) {
            if (closed.get() || !isAuthorizedPeer(deviceId) || activeSession?.deviceId == deviceId) return false
            if (binding.openPgpFingerprint.size !in listOf(20, 32) ||
                binding.openPgpFingerprint.toByteArray().all { it == 0.toByte() }) return false
            if (syncLedgerBindings.put(deviceId, binding) !== binding) syncProgressByPeer.remove(deviceId)
            return true
        }
    }

    /** Remove only after the session stops; the caller retains ownership of its borrowed store. */
    fun unbindSyncLedger(deviceId: DeviceId): Boolean {
        synchronized(operationLock) {
            if (closed.get() || activeSession?.deviceId == deviceId) return false
            syncProgressByPeer.remove(deviceId)
            return syncLedgerBindings.remove(deviceId) != null
        }
    }

    /** Count-only volatile status for the active or most recent Sync round under this peer. */
    fun syncProgress(deviceId: DeviceId): SyncSession.Progress? = syncProgressByPeer[deviceId]

    /** True only when the current Noise session completed bilateral continuous-round negotiation. */
    fun supportsContinuousSyncRounds(deviceId: DeviceId): Boolean =
        synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } }
            ?.supportsContinuousSyncRounds() == true

    /** Queues one coalesced round on the current authenticated session. */
    fun requestSyncRound(deviceId: DeviceId): Boolean =
        synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } }
            ?.requestSyncRound() == true

    /** Whether the user's vault syncs with [deviceId], and how the last round went. */
    fun vaultSyncStatus(deviceId: DeviceId, callback: (org.kryptopass.android.ui.VaultSyncStatus?) -> Unit) =
        vaultSyncTask(callback) {
            val state = vaultSync.state(deviceId)
            org.kryptopass.android.ui.VaultSyncStatus(
                enabled = state != org.kryptopass.android.sync.DebugVaultSync.State.NONE,
                enabledFingerprint = vaultSync.enabledFingerprint(deviceId),
                phase = vaultSyncPhase(deviceId, state).also { phase ->
                    // Log each change once, not per poll.
                    if (loggedPhases.put(deviceId, phase) != phase) {
                        android.util.Log.i("KryptoPassSync", "state=${state.name} phase=$phase remoteSync=${remoteSyncVersions[deviceId]}")
                    }
                },
            )
        }

    /** One-tap retry: ends the session as SUPERSEDED so both ends renegotiate; ignored for ~2 s. */
    fun retryVaultSync(deviceId: DeviceId, callback: (Boolean?) -> Unit) = vaultSyncTask(callback) {
        val now = System.nanoTime()
        val previous = lastRetryNanos[deviceId]
        if (previous != null && now - previous < TimeUnit.SECONDS.toNanos(2)) return@vaultSyncTask true
        lastRetryNanos[deviceId] = now
        autoRenegotiated.remove(deviceId)
        android.util.Log.i("KryptoPassSync", "state=retry_requested")
        val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } }
        if (runtime != null) runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
        else mainHandler.post { reconnectDevice(deviceId) }
        true
    }

    /**
     * Opens the shared ledger for a Desktop the user is enabling, without recording the opt-in:
     * the caller first moves the local vault into it, then calls [activateVaultSync].
     */
    fun prepareVaultSync(
        deviceId: DeviceId,
        fingerprint: String,
        callback: (org.kryptopass.android.ui.PreparedVaultSync?) -> Unit,
    ) = vaultSyncTask(callback) {
        // Only a Desktop with a legacy opt-in reuses a ledger now; any other waits for its vault ID.
        if (vaultSync.state(deviceId) == org.kryptopass.android.sync.DebugVaultSync.State.LEGACY) {
            org.kryptopass.android.ui.PreparedVaultSync(vaultSync.repositoryForEnabling(deviceId, fingerprint))
        } else org.kryptopass.android.ui.PreparedVaultSync(null)
    }

    /**
     * Records the opt-in, binds the ledger to [deviceId] and renegotiates so the next session
     * carries Sync. Also re-renegotiates an already enabled Desktop.
     */
    fun activateVaultSync(deviceId: DeviceId, fingerprint: String) = vaultSyncTask({}) {
        // A legacy opt-in keeps its binding; otherwise Sync waits (pending) for Desktop's vault ID.
        val binding = vaultSync.activate(deviceId)
        android.util.Log.i("KryptoPassSync", "Vault sync enabled for a Desktop; renegotiating session")
        val runtime = synchronized(operationLock) {
            if (binding != null) syncLedgerBindings[deviceId] = binding else syncLedgerBindings.remove(deviceId)
            syncProgressByPeer.remove(deviceId)
            activeSession?.takeIf { it.deviceId == deviceId }
        }
        if (runtime != null) runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
        else mainHandler.post { reconnectDevice(deviceId) }
    }

    /**
     * The user accepted Desktop's new vault link: the binding returns to pending (the old ledger
     * file stays on disk) and the next session adopts the ID Desktop announces.
     */
    fun acceptVaultChange(deviceId: DeviceId, callback: (Boolean?) -> Unit, requireOffer: Boolean = true) = vaultSyncTask(callback) {
        check(!requireOffer || vaultChangeOffers.containsKey(deviceId)) { "vault_sync_no_change_offered" }
        autoRenegotiated.remove(deviceId)
        vaultSync.resetToPending(deviceId)
        val runtime = synchronized(operationLock) {
            syncLedgerBindings.remove(deviceId)
            syncProgressByPeer.remove(deviceId)
            vaultChangeOffers.remove(deviceId)
            activeSession?.takeIf { it.deviceId == deviceId }
        }
        if (runtime != null) runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
        else mainHandler.post { reconnectDevice(deviceId) }
        true
    }

    /** Stops syncing with [deviceId]; the vault and its ledger stay on the phone. */
    fun disableVaultSync(deviceId: DeviceId, callback: (Boolean?) -> Unit) = vaultSyncTask(callback) {
        vaultSync.disable(deviceId)
        vaultChangeOffers.remove(deviceId)
        val runtime = synchronized(operationLock) {
            syncLedgerBindings.remove(deviceId)
            syncProgressByPeer.remove(deviceId)
            activeSession?.takeIf { it.deviceId == deviceId }
        }
        runtime?.requestDisconnect(SessionCloseReason.SUPERSEDED)
        true
    }

    /** The adapter the vault screen binds when some trusted Desktop syncs [fingerprint]. */
    fun vaultSyncRepository(
        fingerprint: String,
        callback: (org.kryptopass.android.vault.SyncedVaultRepository?) -> Unit,
    ) = vaultSyncTask(callback) { vaultSync.repository(fingerprint) }

    private fun vaultSyncPhase(deviceId: DeviceId, state: org.kryptopass.android.sync.DebugVaultSync.State): String {
        if (state == org.kryptopass.android.sync.DebugVaultSync.State.NONE) return "Desactivado"
        // Without a private key Sync stays off; it resumes by itself once a key is added.
        if (heldFingerprintStrings().isEmpty()) return org.kryptopass.android.ui.VaultSyncPhases.PAUSED_NO_KEYS
        if (vaultChangeOffers.containsKey(deviceId)) return org.kryptopass.android.ui.VaultSyncPhases.PEER_CHANGED
        if (state == org.kryptopass.android.sync.DebugVaultSync.State.PENDING) {
            return when (remoteSyncVersions[deviceId]) {
                null -> org.kryptopass.android.ui.VaultSyncPhases.WAITING_DESKTOP
                0 -> org.kryptopass.android.ui.VaultSyncPhases.DESKTOP_NOT_ENABLED
                else -> org.kryptopass.android.ui.VaultSyncPhases.WAITING_RESPONSE
            }
        }
        return when (syncProgressByPeer[deviceId]?.state) {
            SyncSession.State.COMPLETE -> "Sincronizada"
            SyncSession.State.RUNNING -> "Sincronizando…"
            SyncSession.State.DISABLED -> "Activa también «Sincronizar bóveda» en Desktop"
            SyncSession.State.FAILED -> "La última ronda falló; se reintentará al reconectar"
            else -> "Esperando conexión con Desktop"
        }
    }

    /** Runs a vault-sync action on the worker; failures reach the callback as null. */
    private fun <T> vaultSyncTask(callback: (T?) -> Unit, action: () -> T) {
        if (closed.get() || instrumentedTestMode) {
            mainHandler.post { callback(null) }
            return
        }
        worker.execute {
            val result = runCatching {
                check(synchronized(operationLock) {
                    healStaleMaintenanceLocked()
                    !closed.get() && operation?.maintenance != true
                }) { "vault_sync_unavailable" }
                action()
            }
            result.exceptionOrNull()?.let { failure ->
                val code = (failure as? org.kryptopass.sync.SyncException)?.code?.name
                    ?: (failure.javaClass.simpleName + (failure.message?.let { ":" + it.take(80) } ?: ""))
                // The same failure repeats on every poll; log each distinct one once.
                if (code != lastVaultSyncFailure) {
                    lastVaultSyncFailure = code
                    android.util.Log.w("KryptoPassSync", "Vault sync action failed error=$code")
                }
            }
            if (result.isSuccess) lastVaultSyncFailure = null
            mainHandler.post { if (!closed.get()) callback(result.getOrNull()) }
        }
    }

    @Volatile private var lastVaultSyncFailure: String? = null

    /**
     * A maintenance operation is bounded (its worker waits at most 8 s for the session) and always
     * cleared in a finally block. If one is somehow still set long after, drop it so the vault
     * sync actions do not stay unavailable forever.
     */
    private fun healStaleMaintenanceLocked() {
        val stale = operation?.takeIf {
            it.maintenance && System.nanoTime() - it.startedNanos > STALE_MAINTENANCE_NANOS
        } ?: return
        android.util.Log.w("KryptoPassSync", "Stale maintenance operation cleared")
        stale.finished.set(true)
        operation = null
    }

    /** Explicit fixture-only actions. Normal vaults and private-key storage are never accessed. */
    fun runSyntheticSync(deviceId: DeviceId, action: String, recordId: String?,
        callback: (org.kryptopass.android.ui.SyntheticSyncSnapshot?, String?) -> Unit,
    ) = synchronized(operationLock) {
        if (closed.get() || instrumentedTestMode || !syntheticSyncReady ||
            operation?.maintenance == true ||
            action !in setOf("read", "enable", "create", "edit", "delete", "sync")) {
            mainHandler.post { callback(null, "La prueba no está disponible.") }
            return@synchronized
        }
        worker.execute {
            val result = runCatching {
                check(synchronized(operationLock) { !closed.get() && operation?.maintenance != true }) {
                    "synthetic_sync_unavailable"
                }
                if (action == "enable") {
                    val binding = syntheticSyncVault.enable(deviceId)
                    synchronized(operationLock) {
                        val current = syncLedgerBindings[deviceId]
                        check(current == null || current === binding) { "another_vault_is_bound" }
                    }
                }
                if (action in setOf("create", "edit", "delete")) syntheticSyncVault.mutate(deviceId, action, recordId)
                if (action == "sync" || action == "enable") {
                    check(syntheticSyncVault.existingBinding(deviceId) != null)
                    val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } }
                    if (runtime != null) {
                        if (!runtime.requestSyncRound()) runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
                    } else mainHandler.post { reconnectDevice(deviceId) }
                }
                val phase = when (syncProgressByPeer[deviceId]?.state) {
                    SyncSession.State.COMPLETE -> "Última ronda completada"
                    SyncSession.State.RUNNING -> "Sincronizando…"
                    SyncSession.State.DISABLED -> "Activa la prueba también en Desktop y pulsa Sincronizar"
                    SyncSession.State.FAILED -> "La ronda falló. Puedes reintentar Sincronizar"
                    else -> "Esperando una conexión con Sync activado en ambos"
                }
                syntheticSyncVault.snapshot(deviceId, phase, supportsContinuousSyncRounds(deviceId))
            }
            mainHandler.post {
                if (!closed.get()) result.fold(
                    onSuccess = { callback(it, null) },
                    onFailure = { callback(null, "No se pudo abrir o actualizar la bóveda de pruebas. La vinculación y la bóveda local se conservaron.") },
                )
            }
        }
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
                // An auto code is a LAN code that also names a relay room to fall back to.
                val autoFallback = parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC &&
                    parsedBootstrap.relayOrigin != null && parsedBootstrap.copyRoomId()?.also { it.fill(0) } != null
                var internetCarrier = parsedBootstrap.carrier == DebugPairingCarrier.INTERNET_WEBRTC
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
                val networkState = networkPrivacy.currentState()
                if (parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC &&
                    (!networkState.lanAllowed || networkState.settings.relayOnly)) {
                    // The privacy policy forbids LAN; an auto code still has the relay.
                    if (!autoFallback) throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                    internetCarrier = true
                }
                fun openInternetTransport(): DebugWebRtcTransport {
                    val transportSession = parsedBootstrap.copySessionId()
                    val roomId = parsedBootstrap.copyRoomId()
                        ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                    val localId = checkNotNull(identity).publicIdentity().deviceId()
                    try {
                        return DebugWebRtcTransport.forInternetPairing(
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
                transport = if (internetCarrier) openInternetTransport() else when (parsedBootstrap.carrier) {
                    DebugPairingCarrier.LOOPBACK_TCP -> DebugTcpFrameTransport(parsedBootstrap.port)
                    DebugPairingCarrier.LAN_WEBRTC -> {
                        val transportSession = parsedBootstrap.copySessionId()
                        try {
                            DebugWebRtcTransport(appContext, host, parsedBootstrap.port, transportSession)
                        } finally {
                            transportSession.fill(0)
                        }
                    }
                    DebugPairingCarrier.INTERNET_WEBRTC -> openInternetTransport()
                }
                if (!internetCarrier && parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC) {
                    prepareLanPolicy(transport as DebugWebRtcTransport, host)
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
                if (autoFallback && !internetCarrier) {
                    try {
                        (transport as DebugWebRtcTransport).connect(AUTO_LAN_TIMEOUT_MS)
                    } catch (error: PairingLabTransportException) {
                        if (error.error == PairingLabTransportError.CANCELLED) throw error
                        // The LAN address was unreachable: same session, through the relay.
                        android.util.Log.i("KryptoPassPairing", "Auto pairing: LAN failed (${error.error}), trying relay")
                        runCatching { transport.close() }
                        requireActive(op)
                        internetCarrier = true
                        val internetTransport = openInternetTransport()
                        transport = internetTransport
                        synchronized(operationLock) {
                            requireActive(op)
                            op.transport = internetTransport
                        }
                        prepareInternetIce(internetTransport, checkNotNull(identity)) {
                            closed.get() || op.finished.get() || cancellation.isCancelled
                        }
                        requireActive(op)
                        internetTransport.connect()
                    }
                } else {
                    transport.connect()
                }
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
                            host.takeIf { parsedBootstrap.carrier == DebugPairingCarrier.LAN_WEBRTC && !internetCarrier },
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
            } catch (_: DebugTurnUnavailableException) {
                finishOperation(op, PairingLabUiStatus.TURN_UNAVAILABLE)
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
        val op = beginBusyOperation(maintenance = true) ?: return
        postOperationStatus(op, PairingLabUiStatus.MAINTENANCE)
        val runtime = synchronized(operationLock) {
            activeSession?.takeIf { forget == null || it.deviceId == forget }
        }
        // Invalidate a receiver synchronously before the worker removes its trusted identity.
        runtime?.markHumanStopPending()
        val attemptToCancel: DurableRecoveryAttempt?
        val forgetHex = forget?.let(::deviceIdHex)
        synchronized(operationLock) {
            if (forget == null) {
                syncLedgerBindings.clear()
                syncProgressByPeer.clear()
            } else {
                syncLedgerBindings.remove(forget)
                syncProgressByPeer.remove(forget)
            }
            attemptToCancel = durableAttempt?.takeIf { forgetHex == null || deviceIdHex(it.deviceId) == forgetHex }
            if (forgetHex == null) {
                resumeRequested = false
                internetAvailable = false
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
                    syntheticSyncVault.resetOptIns()
                    vaultSync.disableAll()
                    syncLedgerBindings.clear()
                    syncProgressByPeer.clear()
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
                    observers.forEach { it.restart(); it.deliver(null) }
                    android.util.Log.i("KryptoPassPairing", "Pairing profile reset; device directory cleared")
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
                        syntheticSyncVault.revoke(forget)
                        vaultSync.disable(forget)
                        syncLedgerBindings.remove(forget)
                        syncProgressByPeer.remove(forget)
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

    private fun prepareLanPolicy(transport: DebugWebRtcTransport, host: String) {
        val capture = networkPrivacy.captureLan(host)
            ?: throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
        transport.configureLanNetworkPolicy(capture, networkPrivacy::isLanCurrent)
    }

    /** Obtains local TURN ICE settings before an Internet carrier starts gathering candidates. */
    private fun prepareInternetIce(
        transport: DebugWebRtcTransport,
        identity: LabIdentity,
        isCancelled: () -> Boolean,
    ) {
        if (isCancelled()) throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
        val capture = networkPrivacy.captureInternet()
            ?: throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
        transport.configureNetworkPolicy(capture, networkPrivacy::isCurrent)
        when (val loaded = DebugTurnBrokerConfig.load(appContext)) {
            DebugTurnBrokerConfig.LoadResult.Missing -> {
                if (capture.relayOnly && DebugInternetTransportConfig.manualTurnServerCount() == 0) {
                    recoveryLog("turn", "configuration_missing")
                    throw DebugTurnUnavailableException()
                }
                return
            }
            DebugTurnBrokerConfig.LoadResult.Invalid -> {
                recoveryLog("turn", "configuration_invalid")
                throw DebugTurnUnavailableException()
            }
            is DebugTurnBrokerConfig.LoadResult.Valid -> {
                // The current privacy policy and the local broker setting can each require TURN.
                val effectiveSettings = DebugTurnBrokerConfig.Settings(
                    loaded.settings.origin, loaded.settings.relayOnly || capture.relayOnly,
                )
                val result = DebugTurnCredentialClient.fetch(
                    settings = effectiveSettings,
                    identity = identity,
                    isCancelled = isCancelled,
                    onCall = transport::registerTurnBrokerCall,
                    network = capture.network,
                    isPolicyCurrent = transport::isNetworkPolicyCurrent,
                )
                when (result) {
                    is DebugTurnCredentialClient.FetchResult.Available -> transport.setInternetIce(result.bundle)
                    DebugTurnCredentialClient.FetchResult.Cancelled ->
                        throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                    DebugTurnCredentialClient.FetchResult.Unavailable -> {
                        if (effectiveSettings.relayOnly) {
                            recoveryLog("turn", "credentials_unavailable")
                            throw DebugTurnUnavailableException()
                        }
                        transport.setInternetIce(DebugInternetIceBundle.unavailable())
                    }
                }
            }
        }
    }

    internal fun onShutdownComplete(action: () -> Unit) {
        shutdownCompletion.thenRun { action() }
    }

    override fun close() {
        val closingSession = synchronized(operationLock) {
            if (!closed.compareAndSet(false, true)) return
            activeSession
        }
        syncLedgerBindings.clear()
        syncProgressByPeer.clear()
        stop(PairingLabUiStatus.CLOSED, SessionCloseReason.APP_CLOSING)
        closingSession?.requestDisconnect(SessionCloseReason.APP_CLOSING)
        runCatching { syntheticSyncVault.stopOptIns() }
            .onFailure { recoveryLog("sync", "opt_in_cleanup_failed") }
        syntheticTransferScope.cancel()
        syntheticTransferObservers.clear()
        synchronized(operationLock) {
            networkPrivacy.close()
            internetAvailable = false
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
                syncLedgerBindings.clear()
                syncProgressByPeer.clear()
                syntheticSyncVault.close()
                vaultSync.close()
                shutdownCompletion.complete(Unit)
            } catch (failure: Exception) {
                recoveryLog("shutdown", "drain_failed")
                shutdownCompletion.completeExceptionally(failure)
            }
        }
        sessionWorker.shutdown()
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
                synchronized(operationLock) { deviceObservers.values.toList() }.forEach { it.restart() }
                android.util.Log.i("KryptoPassPairing", "Device directory created peers=${identities.size}")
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

    private fun beginBusyOperation(profileLoad: Boolean = false, maintenance: Boolean = false): Operation? {
        return synchronized(operationLock) {
            if (closed.get() || operation != null) return@synchronized null
            Operation(profileLoad = profileLoad, maintenance = maintenance).also { operation = it }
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
        private val pendingSyncRoundRequest = AtomicBoolean(false)
        @Volatile
        private var continuousSyncRoundsAvailable = false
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
        var syntheticKeyTransfer: DebugSyntheticKeyTransfer? = null
            private set
        /** Phone → Desktop sender of this session; enabled only with extension version 3. */
        val keySender = DebugKeyTransferSender()
        @Volatile
        var keySenderEnabled = false
            private set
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

        fun supportsContinuousSyncRounds(): Boolean =
            continuousSyncRoundsAvailable && isCurrent() && !completed.get() && request.get() == null

        fun requestSyncRound(): Boolean {
            if (!supportsContinuousSyncRounds()) return false
            pendingSyncRoundRequest.set(true)
            return true
        }

        fun markHumanStopPending() {
            humanStopRequested.set(true)
            request.compareAndSet(null, SessionCloseReason.USER_REQUESTED)
        }

        fun updateDurableEndpoint(endpoint: LanPeerEndpoint) {
            val idHex = deviceIdHex(peerId)
            if (endpoint.mode != DURABLE_MODE || endpoint.deviceIdHint != idHex ||
                !DebugLanAddress.isAllowed(endpoint.host) || endpoint.port !in 1..65535
            ) return
            val lanEndpoint = RecoveryEndpoint(endpoint.host, endpoint.port, durableMode = true)
            while (true) {
                val current = recoveryEndpoint.get()
                val state = networkPrivacy.currentState()
                if (!DebugRecoveryRoutePolicy.preferLan(current?.isInternetMode == true, true,
                        state.lanAllowed, state.settings.relayOnly)) return
                if (current == lanEndpoint) return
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
            syntheticKeyTransfer?.cancelForSessionStop()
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
                recoveryLog("session_end", "${result.status.name}_${result.reason.name}")
                org.kryptopass.android.sync.SyncActivity.sessionEnded(result.reason.name)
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
                if (!closed.get() && !humanStopRequested.get()) {
                    mainHandler.post { if (!closed.get()) resumeConnections() }
                }
                // Device ids are public and remain usable by a retained, now-inactive handle.
            }
        }

        private fun runCurrentSession(): Termination {
            val helloDeadline = deadlineAfter(System.nanoTime(), HELLO_TIMEOUT_NANOS)
            continuousSyncRoundsAvailable = false
            pendingSyncRoundRequest.set(false)
            var vaultState = org.kryptopass.android.sync.DebugVaultSync.State.NONE
            if (!instrumentedTestMode) {
                try { vaultState = vaultSync.state(peerId) } catch (_: Exception) { return protocolFailure() }
            }
            val syncWanted = vaultState != org.kryptopass.android.sync.DebugVaultSync.State.NONE
            // Without any private key Sync does not start: no engine, no SyncHello, no ledger writes.
            // Binding and ledger are left as they are; the session renegotiates once a key appears.
            val pausedNoKeys = syncWanted && heldFingerprintStrings().isEmpty()
            if (!instrumentedTestMode && !pausedNoKeys && syncLedgerBindings[peerId] == null) {
                try {
                    val binding = vaultSync.existingBinding(peerId)
                        ?: if (syntheticSyncReady) syntheticSyncVault.existingBinding(peerId) else null
                    binding?.let { syncLedgerBindings.putIfAbsent(peerId, it) }
                } catch (_: Exception) {
                    return protocolFailure()
                }
            }
            val syncBinding = if (pausedNoKeys) null else syncLedgerBindings[peerId]
            // Pending adoption: wait for the authenticated Desktop's SyncHello before any ledger exists.
            val pendingAdoption = !pausedNoKeys && syncBinding == null &&
                vaultState == org.kryptopass.android.sync.DebugVaultSync.State.PENDING
            if (syncBinding == null) syncProgressByPeer.remove(peerId)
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
            var syncSession: SyncSession? = null
            var keyTransfer: DebugSyntheticKeyTransfer? = null
            var localSyncVersion = 0
            var localSyncRoundsVersion = 0
            return try {
                request.get()?.let { reason ->
                    return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(reason), reason)
                }
                val localId = session.localDeviceId()
                try {
                    keyTransfer = if (keyTransferReceiverReady()) {
                        var created: DebugSyntheticKeyTransfer? = null
                        created = DebugSyntheticKeyTransfer(
                            context = appContext,
                            manifest = syntheticTransferManifest,
                            peer = peerId,
                            generation = generation,
                            scope = syntheticTransferScope,
                            isCurrent = { created?.let(::ownsSyntheticKeyTransfer) == true },
                            publish = { _, snapshot ->
                                created?.let { transfer -> publishSyntheticTransfer(this, transfer, snapshot) }
                            },
                        )
                        syntheticKeyTransfer = created
                        clearSyntheticTransferFor(this)
                        created
                    } else {
                        syntheticKeyTransfer = null
                        clearSyntheticTransferFor(this)
                        null
                    }
                    syncSession = syncBinding?.let { binding ->
                        val peerDeviceId = expectedPeer.deviceId()
                        try {
                            SyncSession(
                                SyncSession.Binding(
                                    ledger = binding.ledger,
                                    trust = binding.trust,
                                    localDeviceId = ByteString.of(*localId),
                                    authenticatedPeerDeviceId = ByteString.of(*peerDeviceId),
                                    expectedPeerIdentity = syncPublicIdentity(expectedPeer),
                                    expectedOpenPgpFingerprint = binding.openPgpFingerprint,
                                    requirePeerFingerprintMatch = binding.strictPeerFingerprint,
                                ),
                            )
                        } finally {
                            peerDeviceId.fill(0)
                        }
                    }
                    localSyncVersion = if (syncSession != null || pendingAdoption) SyncSession.SYNC_VERSION else 0
                    localSyncRoundsVersion = if (syncSession != null || pendingAdoption) CONTINUOUS_SYNC_ROUNDS_VERSION else 0
                    syncSession?.let {
                        if (syncLedgerBindings[peerId] === syncBinding) syncProgressByPeer[peerId] = it.progress()
                    }
                    session.sendMessage(
                        MessageType.MESSAGE_TYPE_SESSION_HELLO,
                        SessionHello(
                            session_version = SESSION_VERSION,
                            device_id = ByteString.of(*localId),
                            reconnect_port = 0,
                            // Version 3 also lets this phone send its own vault identity, so it is
                            // advertised whenever either direction can work on this device.
                            synthetic_key_transfer_version = if (keyTransfer != null || canSendVaultKey()) {
                                DebugKeyTransferSender.CAPABILITY_VERSION
                            } else 0,
                            sync_version = localSyncVersion,
                            sync_rounds_version = localSyncRoundsVersion,
                            vault_keys_version = VAULT_KEYS_VERSION,
                        ),
                        SESSION_IO_TIMEOUT_MS,
                    )
                } finally {
                    localId.fill(0)
                }
                runLoop(
                    helloDeadline, syncSession, localSyncVersion, localSyncRoundsVersion, syncBinding, keyTransfer,
                    pendingAdoption = pendingAdoption, syncWanted = syncWanted, keysHeldAtStart = !pausedNoKeys,
                )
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
            } finally {
                keyTransfer?.close()
                if (syntheticKeyTransfer === keyTransfer) syntheticKeyTransfer = null
                keySender.disconnected()
                keySenderEnabled = false
                continuousSyncRoundsAvailable = false
                pendingSyncRoundRequest.set(false)
                syncSession?.let {
                    it.close()
                    if (syncLedgerBindings[peerId] === syncBinding) {
                        syncProgressByPeer[peerId] = it.progress()
                    } else {
                        syncProgressByPeer.remove(peerId)
                    }
                }
                adoptedSyncSession?.let {
                    it.close()
                    if (syncLedgerBindings[peerId] === adoptedSyncBinding) {
                        syncProgressByPeer[peerId] = it.progress()
                    } else {
                        syncProgressByPeer.remove(peerId)
                    }
                }
                adoptedSyncSession = null
                adoptedSyncBinding = null
                remoteSyncVersions.remove(peerId)
            }
        }

        /** Engine and binding created mid-session by an adoption; closed with the session. */
        private var adoptedSyncSession: SyncSession? = null
        private var adoptedSyncBinding: DebugSyncLedgerBinding? = null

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

        private fun runLoop(
            helloDeadline: Long,
            initialSyncSession: SyncSession?,
            localSyncVersion: Int,
            localSyncRoundsVersion: Int,
            initialSyncBinding: DebugSyncLedgerBinding?,
            keyTransfer: DebugSyntheticKeyTransfer?,
            pendingAdoption: Boolean,
            syncWanted: Boolean,
            keysHeldAtStart: Boolean,
        ): Termination {
            var syncSession = initialSyncSession
            var syncBinding = initialSyncBinding
            var adoptionPending = pendingAdoption
            var negotiatedRemoteSyncVersion = 0
            var negotiatedContinuous = false
            var pendingWaitStart = 0L
            var nextTrustCheck = deadlineAfter(System.nanoTime(), TRUST_CHECK_INTERVAL_NANOS)
            var connected = false
            var syntheticTransferNegotiated = false
            var keyTransferVersion = 0
            var lastReceivedNonce: Long? = null
            var pendingNonce: Long? = null
            var nextOutboundNonce = 1L
            var nextPingAt = Long.MAX_VALUE
            var pongDeadline = Long.MAX_VALUE
            val pendingPongs = java.util.ArrayDeque<Long>()
            val rateLimiter = ControlRateLimiter()
            val syncRateLimiter = ControlRateLimiter(2_048)
            val dataRateLimiter = ControlRateLimiter(4_096)
            // Remote advertised VaultKeys support; the last list sent is kept to send once per change.
            var remoteVaultKeysVersion = 0
            var lastSentVaultKeys: List<ByteString>? = null

            /** Sends the held-private-key fingerprints when they differ from what the peer last received. */
            fun sendVaultKeysIfChanged() {
                if (remoteVaultKeysVersion < 1) return
                val current = heldPrivateKeyFingerprints()
                if (current == lastSentVaultKeys) return
                session.sendMessage(
                    MessageType.MESSAGE_TYPE_VAULT_KEYS,
                    VaultKeys(openpgp_fingerprints = current),
                    SESSION_IO_TIMEOUT_MS,
                )
                lastSentVaultKeys = current
            }

            fun failedSyncTermination(failure: SyncSessionFailure?): Termination =
                if (failure == SyncSessionFailure.UNTRUSTED_PEER) {
                    Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        DeviceDisconnectReason.TRUST_REVOKED,
                        SessionCloseReason.TRUST_REVOKED,
                    )
                } else protocolFailure()

            var loggedSyncProgress: SyncSession.Progress? = null
            var loggedSyncPhase: String? = null
            fun publishSyncProgress() {
                syncSession?.let {
                    if (syncLedgerBindings[peerId] === syncBinding) {
                        val progress = it.progress()
                        syncProgressByPeer[peerId] = progress
                        org.kryptopass.android.sync.SyncActivity.progress(progress, it.phaseName)
                        if (progress != loggedSyncProgress || it.phaseName != loggedSyncPhase) {
                            android.util.Log.i("KryptoPassSync", "Progress ${it.diagnostics()}")
                            loggedSyncProgress = progress
                            loggedSyncPhase = it.phaseName
                        }
                    } else {
                        syncProgressByPeer.remove(peerId)
                        org.kryptopass.android.sync.SyncActivity.syncStopped()
                    }
                }
            }

            // A Sync failure suspends Sync for the rest of this session; the authenticated
            // connection stays up. Only a revoked peer still ends the session.
            var syncSuspended = false
            fun suspendSyncOrTerminate(failure: SyncSessionFailure?): Termination? {
                if (failure == SyncSessionFailure.UNTRUSTED_PEER) return failedSyncTermination(failure)
                if (!syncSuspended) {
                    android.util.Log.w("KryptoPassSync", "Sync failed; suspended for this session failure=${failure?.name} ${syncSession?.diagnostics().orEmpty()}")
                    org.kryptopass.android.sync.SyncActivity.failed(failure?.name ?: "UNKNOWN")
                    publishSyncProgress()
                    syncSuspended = true
                    continuousSyncRoundsAvailable = false
                }
                return null
            }

            /**
             * Adopts the vault ID of the first SyncHello from the authenticated Desktop of a PENDING
             * binding, then runs the normal engine with that hello. Any invalid input or storage
             * failure suspends Sync for this session only; the pending state stays.
             */
            fun startAdoptedEngine(remoteHello: SyncHello): Termination? {
                fun suspendFor(code: String): Termination? {
                    android.util.Log.w("KryptoPassSync", "Adoption refused; Sync suspended for this session failure=$code")
                    org.kryptopass.android.sync.SyncActivity.failed(code)
                    syncSuspended = true
                    continuousSyncRoundsAvailable = false
                    return null
                }
                val peerDeviceId = expectedPeer.deviceId()
                val fromPeer = try { MessageDigest.isEqual(remoteHello.device_id.toByteArray(), peerDeviceId) } finally { peerDeviceId.fill(0) }
                if (!fromPeer || remoteHello.vault_id.size != 16 || remoteHello.vault_id.toByteArray().all { it == 0.toByte() } ||
                    remoteHello.openpgp_fingerprint.size !in listOf(20, 32) ||
                    remoteHello.openpgp_fingerprint.toByteArray().all { it == 0.toByte() } ||
                    remoteHello.known_revision_count < 0L ||
                    negotiatedRemoteSyncVersion != SyncSession.SYNC_VERSION
                ) return suspendFor(SyncSessionFailure.INVALID_HELLO.name)
                val binding = try {
                    vaultSync.adopt(peerId, remoteHello.vault_id)
                } catch (_: Exception) {
                    return suspendFor(SyncSessionFailure.STORAGE.name)
                }
                val engine = try {
                    val localId = session.localDeviceId()
                    val peerBytes = expectedPeer.deviceId()
                    try {
                        SyncSession(
                            SyncSession.Binding(
                                ledger = binding.ledger,
                                trust = binding.trust,
                                localDeviceId = ByteString.of(*localId),
                                authenticatedPeerDeviceId = ByteString.of(*peerBytes),
                                expectedPeerIdentity = syncPublicIdentity(expectedPeer),
                                expectedOpenPgpFingerprint = binding.openPgpFingerprint,
                                requirePeerFingerprintMatch = false,
                            ),
                        )
                    } finally { localId.fill(0); peerBytes.fill(0) }
                } catch (_: Exception) {
                    return suspendFor(SyncSessionFailure.INVALID_BINDING.name)
                }
                synchronized(operationLock) { syncLedgerBindings[peerId] = binding }
                autoRenegotiated.remove(peerId)
                adoptedSyncSession = engine
                adoptedSyncBinding = binding
                syncSession = engine
                syncBinding = binding
                if (negotiatedContinuous && !engine.enableContinuousRounds()) return protocolFailure()
                engine.start(SyncSession.SYNC_VERSION, negotiatedRemoteSyncVersion)
                continuousSyncRoundsAvailable = negotiatedContinuous && engine.state == SyncSession.State.RUNNING
                if (engine.state == SyncSession.State.RUNNING) {
                    engine.onMessage(MessageType.MESSAGE_TYPE_SYNC_HELLO, remoteHello)
                }
                publishSyncProgress()
                if (engine.state == SyncSession.State.FAILED) return suspendSyncOrTerminate(engine.failureCode)
                return null
            }

            fun sendSyntheticPending(): Boolean {
                if (keySenderEnabled) {
                    keySender.nextOutbound()?.let { (type, payload) ->
                        session.sendMessage(type, payload, SESSION_IO_TIMEOUT_MS)
                        return true
                    }
                }
                val transfer = keyTransfer ?: return false
                val frame = transfer.pollOutbound() ?: return false
                val receiptId = frame.receiptId
                if (receiptId != null) {
                    transfer.sendReceipt(receiptId) {
                        session.sendMessage(frame.type, frame.payload, SESSION_IO_TIMEOUT_MS)
                    }
                } else if (frame.decisionId != null && frame.decisionAccepted != null) {
                    transfer.sendDecision(frame.decisionId, frame.decisionAccepted) {
                        session.sendMessage(frame.type, frame.payload, SESSION_IO_TIMEOUT_MS)
                    }
                } else {
                    session.sendMessage(frame.type, frame.payload, SESSION_IO_TIMEOUT_MS)
                }
                return true
            }

            fun logSyncFrame(direction: String, type: MessageType, payload: com.squareup.wire.Message<*, *>) {
                if (payload is SyncChunk && payload.chunk_index != 0 && payload.chunk_index + 1 != payload.chunk_count) return
                val details = when (payload) {
                    is SyncHello -> "revisions=${payload.known_revision_count}"
                    is SyncManifest -> "page=${payload.page_index} last=${payload.last_page} heads=${payload.heads.size}"
                    is SyncRequest -> "revisions=${payload.revisions.size}"
                    is SyncChunk -> "chunk=${payload.chunk_index} chunks=${payload.chunk_count} bytes=${payload.data_.size}"
                    is SyncAck -> "status=${payload.status.name}"
                    else -> ""
                }
                android.util.Log.d("KryptoPassSync", "$direction type=${type.name} $details ${syncSession?.diagnostics().orEmpty()}")
            }

            fun sendOnePendingFrame(): Termination? {
                if (pendingPongs.isNotEmpty()) {
                    session.sendMessage(
                        MessageType.MESSAGE_TYPE_SESSION_PONG,
                        SessionPong(nonce = pendingPongs.removeFirst()),
                        SESSION_IO_TIMEOUT_MS,
                    )
                    return null
                }
                if (sendSyntheticPending()) return null
                if (syncSuspended) return null
                val engine = syncSession ?: return null
                engine.tick()
                publishSyncProgress()
                if (engine.state == SyncSession.State.FAILED) {
                    return suspendSyncOrTerminate(engine.failureCode)
                }
                val outbound = engine.poll()
                publishSyncProgress()
                if (engine.state == SyncSession.State.FAILED) {
                    return suspendSyncOrTerminate(engine.failureCode)
                }
                if (outbound != null) {
                    logSyncFrame("tx_queued", outbound.type, outbound.payload)
                    session.sendMessage(outbound.type, outbound.payload, SESSION_IO_TIMEOUT_MS)
                    logSyncFrame("tx_sent", outbound.type, outbound.payload)
                }
                return null
            }

            while (true) {
                var sentOutboundFrame = false
                request.get()?.let { reason ->
                    runCatching { sendSyntheticPending() }
                    return Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        disconnectReason(reason),
                        reason,
                    )
                }

                var now = System.nanoTime()
                if (connected && pendingSyncRoundRequest.getAndSet(false)) {
                    if (syncSuspended || syncSession?.requestRound() != true) continuousSyncRoundsAvailable = false
                }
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
                    if (connected) sendVaultKeysIfChanged()
                    // Gaining or losing the last key changes whether Sync may run: renegotiate.
                    // Safety net: Desktop supports Sync but no SyncHello came; renegotiate once per peer.
                    if (connected && adoptionPending && pendingWaitStart != 0L &&
                        now - pendingWaitStart > PENDING_HELLO_GRACE_NANOS && autoRenegotiated.add(peerId)
                    ) {
                        android.util.Log.i("KryptoPassSync", "state=pending_no_hello_renegotiate")
                        return Termination(
                            DeviceConnectionStatus.DISCONNECTED,
                            disconnectReason(SessionCloseReason.SUPERSEDED),
                            SessionCloseReason.SUPERSEDED,
                        )
                    }
                    // Never while a key import/transfer, a removal or another operation is running: it
                    // must finish its challenge and receipt first; the next check then renegotiates.
                    val keyWorkRunning = keyTransfer?.inProgress == true || keySender.active ||
                        synchronized(operationLock) { operation != null }
                    if (connected && syncWanted && !keyWorkRunning &&
                        heldFingerprintStrings().isNotEmpty() != keysHeldAtStart
                    ) {
                        android.util.Log.i("KryptoPassSync", "Key availability changed; renegotiating session")
                        return Termination(
                            DeviceConnectionStatus.DISCONNECTED,
                            disconnectReason(SessionCloseReason.SUPERSEDED),
                            SessionCloseReason.SUPERSEDED,
                        )
                    }
                }
                val ticking = syncSession
                if (connected && ticking != null && !syncSuspended) {
                    if (syncLedgerBindings[peerId] !== syncBinding) return requestedTermination()
                    ticking.tick()
                    publishSyncProgress()
                    if (ticking.state == SyncSession.State.FAILED) {
                        suspendSyncOrTerminate(ticking.failureCode)?.let { return it }
                    }
                }
                if (connected && pendingPongs.isNotEmpty()) {
                    session.sendMessage(
                        MessageType.MESSAGE_TYPE_SESSION_PONG,
                        SessionPong(nonce = pendingPongs.removeFirst()),
                        SESSION_IO_TIMEOUT_MS,
                    )
                    sentOutboundFrame = true
                }
                if (connected && !sentOutboundFrame && sendSyntheticPending()) {
                    sentOutboundFrame = true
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
                if (connected && !sentOutboundFrame && pendingNonce == null &&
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
                    sentOutboundFrame = true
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
                if (connected && keySenderEnabled && keySender.hasPendingOutput) {
                    waitNanos = minRemaining(waitNanos, deadlineAfter(currentTime, SYNC_OUTBOUND_POLL_NANOS), currentTime)
                }
                if (connected && !syncSuspended && syncSession?.hasPendingOutput() == true) {
                    waitNanos = minRemaining(
                        waitNanos,
                        deadlineAfter(currentTime, SYNC_OUTBOUND_POLL_NANOS),
                        currentTime,
                    )
                }
                val timeoutMillis = ((waitNanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI)
                    .coerceIn(1L, MAX_RECEIVE_TIMEOUT_MILLIS)
                val decoded = session.receiveMessage(timeoutMillis)
                if (decoded == null) {
                    if (connected && !sentOutboundFrame) {
                        sendOnePendingFrame()?.let { return it }
                    }
                    continue
                }
                request.get()?.let { reason ->
                    return Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        disconnectReason(reason),
                        reason,
                    )
                }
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
                val isSyncChunk = decoded.messageType == MessageType.MESSAGE_TYPE_SYNC_CHUNK
                val isSyntheticKeyChunk = decoded.messageType == MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK
                val isSyncControl = when (decoded.messageType) {
                    MessageType.MESSAGE_TYPE_SYNC_HELLO, MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
                    MessageType.MESSAGE_TYPE_SYNC_REQUEST, MessageType.MESSAGE_TYPE_SYNC_COMMIT,
                    MessageType.MESSAGE_TYPE_SYNC_ACK, MessageType.MESSAGE_TYPE_SYNC_CONFLICT -> true
                    else -> false
                }
                if (decoded.channel == Channel.DATA) {
                    if (!(isSyncChunk || isSyntheticKeyChunk) || !dataRateLimiter.allow(now)) return protocolFailure()
                } else if (isSyncChunk || isSyntheticKeyChunk || !(if (isSyncControl) syncRateLimiter else rateLimiter).allow(now)) {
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
                        val continuousRoundsNegotiated = (syncSession != null || adoptionPending) &&
                            localSyncVersion == SyncSession.SYNC_VERSION && hello.sync_version == SyncSession.SYNC_VERSION &&
                            localSyncRoundsVersion == CONTINUOUS_SYNC_ROUNDS_VERSION &&
                            hello.sync_rounds_version == CONTINUOUS_SYNC_ROUNDS_VERSION
                        negotiatedRemoteSyncVersion = hello.sync_version
                        remoteSyncVersions[peerId] = hello.sync_version
                        if (adoptionPending && hello.sync_version == SyncSession.SYNC_VERSION) {
                            pendingWaitStart = System.nanoTime()
                        }
                        negotiatedContinuous = continuousRoundsNegotiated
                        if (continuousRoundsNegotiated && syncSession?.enableContinuousRounds() == false) {
                            return protocolFailure()
                        }
                        keyTransferVersion = if (keyTransfer != null || canSendVaultKey()) {
                            minOf(hello.synthetic_key_transfer_version, DebugKeyTransferSender.CAPABILITY_VERSION)
                        } else 0
                        syntheticTransferNegotiated = keyTransferVersion >= 1
                        keySenderEnabled = keyTransferVersion >= DebugKeyTransferSender.CAPABILITY_VERSION
                        android.util.Log.i(
                            "KryptoPassKeySend",
                            "Key transfer negotiated version=$keyTransferVersion receiver=${keyTransfer != null} sender=$keySenderEnabled",
                        )
                        android.util.Log.i("KryptoPassSync", "Negotiated local_version=$localSyncVersion remote_version=${hello.sync_version} continuous=$continuousRoundsNegotiated")
                        org.kryptopass.android.sync.SyncActivity.sessionConnected(
                            (syncSession != null || adoptionPending) && hello.sync_version == SyncSession.SYNC_VERSION,
                        )
                        remoteVaultKeysVersion = hello.vault_keys_version
                        // Must precede the first SyncHello, which only leaves through the polling below.
                        sendVaultKeysIfChanged()
                        val startedEngine = syncSession
                        startedEngine?.start(localSyncVersion, hello.sync_version)
                        continuousSyncRoundsAvailable = continuousRoundsNegotiated &&
                            startedEngine?.state == SyncSession.State.RUNNING
                        publishSyncProgress()
                        if (startedEngine?.state == SyncSession.State.FAILED) {
                            suspendSyncOrTerminate(startedEngine.failureCode)?.let { return it }
                        }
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
                        if (pendingPongs.size >= MAX_PENDING_PONGS) return protocolFailure()
                        pendingPongs.addLast(nonce)
                    }
                    MessageType.MESSAGE_TYPE_VAULT_KEYS -> {
                        // Validated by the codec; this phone never acts on the peer's list.
                        if (!connected || remoteVaultKeysVersion < 1 || decoded.payload !is VaultKeys) {
                            return protocolFailure()
                        }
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
                        val closeReason = SessionCloseReason.entries.firstOrNull { it.wireValue == close.reason }
                        recoveryLog("remote_close", closeReason?.name ?: "UNKNOWN")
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
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER -> {
                        if (!connected || !syntheticTransferNegotiated) return protocolFailure()
                        val offer = decoded.payload as? SyntheticKeyOffer ?: return protocolFailure()
                        val transfer = keyTransfer
                        // One operation per session across both directions (docs/key-transfer-v3.md).
                        if (transfer == null || keySender.active) {
                            android.util.Log.w(
                                "KryptoPassKeySend",
                                "Incoming key offer refused receiver=${transfer != null} sending=${keySender.active}",
                            )
                            session.sendMessage(
                                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                                SyntheticKeyAbort(transfer_id = offer.transfer_id, code = AbortCode.ABORT_CODE_FAILED),
                                SESSION_IO_TIMEOUT_MS,
                            )
                            continue
                        }
                        if (!transfer.onOffer(
                                offer,
                                negotiatedVersion = minOf(keyTransferVersion, DebugSyntheticKeyTransfer.CAPABILITY_VERSION),
                                allowHumanAcceptance = canApproveSyntheticKeyTransfer(),
                            )
                        ) return protocolFailure()
                    }
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> {
                        if (!connected || !syntheticTransferNegotiated) return protocolFailure()
                        val transfer = keyTransfer ?: return protocolFailure()
                        val chunk = decoded.payload as? SyntheticKeyChunk ?: return protocolFailure()
                        if (!transfer.onChunk(chunk)) return protocolFailure()
                    }
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE -> {
                        if (!connected || !syntheticTransferNegotiated) return protocolFailure()
                        val transfer = keyTransfer ?: return protocolFailure()
                        val complete = decoded.payload as? SyntheticKeyComplete ?: return protocolFailure()
                        transfer.onComplete(complete)?.let { abort ->
                            session.sendMessage(abort.type, abort.payload, SESSION_IO_TIMEOUT_MS)
                        }
                    }
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> {
                        if (!connected || !syntheticTransferNegotiated) return protocolFailure()
                        val abort = decoded.payload as? SyntheticKeyAbort ?: return protocolFailure()
                        if (keySender.owns(abort.transfer_id.toByteArray())) {
                            keySender.onAbort(abort)
                        } else {
                            val transfer = keyTransfer ?: return protocolFailure()
                            if (!transfer.onRemoteAbort(abort)) return protocolFailure()
                        }
                    }
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION -> {
                        if (!connected || !keySenderEnabled) return protocolFailure()
                        val decision = decoded.payload as? SyntheticKeyDecision ?: return protocolFailure()
                        // A stale decision is a transfer error, never a session teardown.
                        keySender.onDecision(decision)
                    }
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT -> {
                        if (!connected || !keySenderEnabled) return protocolFailure()
                        val receipt = decoded.payload as? SyntheticKeyReceipt ?: return protocolFailure()
                        keySender.onReceipt(receipt)
                    }
                    MessageType.MESSAGE_TYPE_SYNC_HELLO,
                    MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
                    MessageType.MESSAGE_TYPE_SYNC_REQUEST,
                    MessageType.MESSAGE_TYPE_SYNC_CHUNK,
                    MessageType.MESSAGE_TYPE_SYNC_COMMIT,
                    MessageType.MESSAGE_TYPE_SYNC_ACK,
                    MessageType.MESSAGE_TYPE_SYNC_CONFLICT -> {
                        if (!connected) return protocolFailure()
                        if (syncSession == null && adoptionPending && decoded.messageType == MessageType.MESSAGE_TYPE_SYNC_HELLO) {
                            adoptionPending = false
                            val hello = decoded.payload as? SyncHello ?: return protocolFailure()
                            startAdoptedEngine(hello)?.let { return it }
                            continue
                        }
                        // The trusted Desktop re-created its binding: surface it, never adopt silently.
                        val changedHello = decoded.payload as? SyncHello
                        val currentVault = syncBinding?.takeIf { it.realVault }?.ledger?.vaultId
                        if (changedHello != null && currentVault != null && syncSession != null &&
                            changedHello.vault_id != currentVault && changedHello.vault_id.size == 16 &&
                            changedHello.vault_id.toByteArray().any { it != 0.toByte() } &&
                            changedHello.device_id == ByteString.of(*expectedPeer.deviceId())
                        ) {
                            if (vaultChangeOffers.put(peerId, changedHello.vault_id) != changedHello.vault_id) {
                                android.util.Log.i("KryptoPassSync", "peer announced another vault id")
                            }
                            syncSuspended = true
                            continuousSyncRoundsAvailable = false
                            org.kryptopass.android.sync.SyncActivity.syncStopped()
                            continue
                        }
                        // Paused without keys: a late peer message is ignored, never answered.
                        if (syncSession == null && syncWanted && !keysHeldAtStart) continue
                        val engine = syncSession ?: return protocolFailure()
                        // After a local Sync failure the peer may still send its pending round.
                        if (!syncSuspended) {
                            logSyncFrame("rx", decoded.messageType, decoded.payload)
                            engine.onMessage(decoded.messageType, decoded.payload)
                            publishSyncProgress()
                            if (engine.state == SyncSession.State.FAILED) {
                                suspendSyncOrTerminate(engine.failureCode)?.let { return it }
                            }
                        }
                    }
                    else -> return protocolFailure()
                }

                if (connected && !sentOutboundFrame) {
                    sendOnePendingFrame()?.let { return it }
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

        fun ownsSyntheticKeyTransfer(transfer: DebugSyntheticKeyTransfer): Boolean =
            syntheticKeyTransfer === transfer && isCurrent() && request.get() == null &&
                !humanStopRequested.get() && !completed.get()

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
                ensureEndpointPolicy(endpoint)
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
                if (!endpoint.isInternetMode) prepareLanPolicy(attemptTransport, endpoint.host)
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

    private class ControlRateLimiter(private val maximum: Int = MAX_CONTROL_MESSAGES_PER_SECOND) {
        private var windowStart = System.nanoTime()
        private var count = 0

        fun allow(now: Long): Boolean {
            if (now - windowStart >= CONTROL_RATE_WINDOW_NANOS) {
                windowStart = now
                count = 0
            }
            count++
            return count <= maximum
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

        /**
         * A replaced directory restarts its revisions; forget the old ones so the screen
         * shows the new directory, or its absence, without having to resubscribe.
         */
        @Synchronized
        fun restart() {
            lastRevision = -1L
            deliveredReadySnapshot = false
            deliveredLoadingSnapshot = false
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
        val startedNanos: Long = System.nanoTime(),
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
                val state = networkPrivacy.currentState()
                if (!DebugRecoveryRoutePolicy.preferLan(current.isInternetMode, true,
                        state.lanAllowed, state.settings.relayOnly)) return
                if (current == lanEndpoint) return
                if (endpoint.compareAndSet(current, lanEndpoint)) {
                    recoverySignal.signal()
                    // Wake an Internet wait immediately; cleanup starts a fresh LAN attempt.
                    if (current.isInternetMode) cancel()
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
        // Short enough that an unreachable LAN address falls back to the relay quickly.
        private const val AUTO_LAN_TIMEOUT_MS = 8_000L
        private const val MAX_RESUME_CONNECT_MILLIS = 30_000L
        private const val SESSION_VERSION = 1
        private const val CONTINUOUS_SYNC_ROUNDS_VERSION = 1
        private const val SESSION_IO_TIMEOUT_MS = 3_000L
        private const val HELLO_TIMEOUT_NANOS = 30_000_000_000L
        private const val TRUST_CHECK_INTERVAL_NANOS = 1_000_000_000L
        private const val VAULT_KEYS_VERSION = 1
        private const val MAX_VAULT_KEYS = 8
        private val PENDING_HELLO_GRACE_NANOS = TimeUnit.SECONDS.toNanos(20)
        private val STALE_MAINTENANCE_NANOS = TimeUnit.SECONDS.toNanos(30)
        private const val RECEIVE_POLL_NANOS = 250_000_000L
        private const val SYNC_OUTBOUND_POLL_NANOS = 1_000_000L
        private const val MAX_RECEIVE_TIMEOUT_MILLIS = 250L
        private const val PING_INTERVAL_NANOS = 3_000_000_000L
        private const val PONG_TIMEOUT_NANOS = 6_000_000_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val CONTROL_RATE_WINDOW_NANOS = 1_000_000_000L
        private const val MAX_CONTROL_MESSAGES_PER_SECOND = 32
        private const val MAX_PENDING_PONGS = 32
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
