package org.kryptopass.android.pairing

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.pairinglab.EstablishedSession
import org.kryptopass.pairinglab.LabIdentity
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

enum class PairingLabUiStatus {
    NO_PROFILE,
    PROFILE_READY,
    PROFILE_ERROR,
    TRUST_ERROR,
    LOADING_PROFILE,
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
    FAILED,
    CONNECTION_ERROR,
    CLOSING,
    CLOSED,
}

/** Lifecycle-owned runner/controller for the debug-only emulator pairing screen. */
class DebugPairingController(
    context: Context,
    private val ui: Ui,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-controller").apply { isDaemon = true }
    },
) : AutoCloseable {
    interface Ui {
        fun onStatus(status: PairingLabUiStatus)

        fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision>
    }

    private val appContext = context.applicationContext
    private val identityStore = DebugPairingIdentityStore(appContext)
    private val profileId = parseProfileId(DebugPairingIdentityStore.EMULATOR_PROFILE_NAME)
    private val closed = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusRevision = AtomicLong()
    private val operationLock = Any()
    private var operation: Operation? = null
    private var establishedSession: EstablishedSession? = null
    @Volatile
    private var profileReady = false

    init {
        requireDebugBuild()
        refreshProfileState()
    }

    fun refreshProfileState() {
        val op = beginBusyOperation() ?: return
        postOperationStatus(op, PairingLabUiStatus.LOADING_PROFILE)
        worker.execute {
            try {
                val status = when (val result = identityStore.profileState(profileId)) {
                    is SecurityResult.Failure -> PairingLabUiStatus.PROFILE_ERROR
                    is SecurityResult.Success -> when (result.value) {
                        DebugProfileState.ABSENT -> PairingLabUiStatus.NO_PROFILE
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
                finishOperation(op, status)
            } catch (_: Exception) {
                profileReady = false
                finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
            } finally {
                clearOperation(op)
            }
        }
    }

    /** Explicitly creates the emulator profile; connection never creates a missing identity. */
    fun createProfile() {
        val op = beginBusyOperation() ?: return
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
                        val status = prepareTrust(checkNotNull(identity))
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
    fun connect(code: String, reconnect: Boolean, manualHost: String = "") {
        if (!profileReady) return
        val op = beginBusyOperation() ?: return
        postOperationStatus(op, PairingLabUiStatus.CONNECTING)
        worker.execute {
            var bootstrap: DebugPairingBootstrap? = null
            var transport: DebugConnectableTransport? = null
            var identity: LabIdentity? = null
            try {
                requireActive(op)
                when (val parsed = DebugPairingBootstrapParser.parse(code)) {
                    is BootstrapParseResult.Failure -> {
                        finishOperation(op, when (parsed.reason) {
                            BootstrapFailure.EXPIRED -> PairingLabUiStatus.EXPIRED
                            BootstrapFailure.MALFORMED -> PairingLabUiStatus.FAILED
                        })
                        return@execute
                    }
                    is BootstrapParseResult.Success -> bootstrap = parsed.value
                }
                val parsedBootstrap = checkNotNull(bootstrap)
                if (reconnect != (parsedBootstrap is DebugPairingBootstrap.Reconnect)) {
                    finishOperation(op, PairingLabUiStatus.FAILED)
                    return@execute
                }
                val loaded = identityStore.loadExisting(profileId)
                identity = when (loaded) {
                    is SecurityResult.Success -> loaded.value
                    is SecurityResult.Failure -> {
                        profileReady = false
                        finishOperation(op, PairingLabUiStatus.PROFILE_ERROR)
                        return@execute
                    }
                }
                val publicIdentity = identity.publicIdentity()
                val trust = DebugTrustRepository(appContext, profileId, publicIdentity.deviceId())
                trust.prepare()
                val cancellation = op.cancellation
                val host = manualHost.trim().ifEmpty { parsedBootstrap.host }
                if (manualHost.isNotBlank() && parsedBootstrap.carrier != DebugPairingCarrier.LAN_WEBRTC) {
                    finishOperation(op, PairingLabUiStatus.FAILED)
                    return@execute
                }
                transport = when (parsedBootstrap.carrier) {
                    DebugPairingCarrier.LOOPBACK_TCP -> DebugTcpFrameTransport(parsedBootstrap.port)
                    DebugPairingCarrier.LAN_WEBRTC -> {
                        if (!DebugLanAddress.isAllowed(host)) {
                            finishOperation(op, PairingLabUiStatus.FAILED)
                            return@execute
                        }
                        val transportSession = parsedBootstrap.copySessionId()
                        try {
                            DebugWebRtcTransport(appContext, host, parsedBootstrap.port, transportSession)
                        } finally {
                            transportSession.fill(0)
                        }
                    }
                }
                synchronized(operationLock) {
                    requireActive(op)
                    op.transport = transport
                }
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
                    synchronized(operationLock) {
                        if (op.finished.get() || closed.get()) {
                            session.close()
                        } else {
                            establishedSession?.close()
                            establishedSession = session
                            op.transport = null // established session now owns it
                        }
                    }
                    finishOperation(op, if (reconnect) PairingLabUiStatus.RECONNECTED else PairingLabUiStatus.TRUSTED)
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
                if (op.transport != null) {
                    op.transport?.close()
                    op.transport = null
                } else if (establishedSession == null) {
                    transport?.close()
                }
                clearOperation(op)
            }
        }
    }

    fun cancel() {
        stop(PairingLabUiStatus.CANCELLED)
    }

    fun disconnect() {
        stop(PairingLabUiStatus.CLOSED)
    }

    private fun stop(finalStatus: PairingLabUiStatus) {
        val (op, session) = synchronized(operationLock) {
            val current = operation
            val session = establishedSession
            establishedSession = null
            if (current != null) {
                current.finished.set(true)
                current.terminalStatus = finalStatus
                postStatus(PairingLabUiStatus.CLOSING)
            } else {
                postStatus(finalStatus)
            }
            current to session
        }
        op?.cancellation?.cancel()
        op?.pendingApproval?.complete(LocalDecision.CANCEL)
        op?.uiApproval?.complete(LocalDecision.CANCEL)
        op?.transport?.cancel()
        session?.close()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancel()
        synchronized(operationLock) {
            establishedSession?.close()
            establishedSession = null
        }
        worker.shutdownNow()
    }

    private fun prepareTrust(identity: LabIdentity): PairingLabUiStatus = try {
        DebugTrustRepository(appContext, profileId, identity.publicIdentity().deviceId()).prepare()
        PairingLabUiStatus.PROFILE_READY
    } catch (_: DebugTrustStoreException) {
        PairingLabUiStatus.TRUST_ERROR
    }

    private fun beginBusyOperation(): Operation? = synchronized(operationLock) {
        if (closed.get() || operation != null) return@synchronized null
        Operation().also { operation = it }
    }

    private fun finishOperation(op: Operation, status: PairingLabUiStatus) {
        synchronized(operationLock) {
            if (op.finished.compareAndSet(false, true)) op.terminalStatus = status
        }
    }

    private fun clearOperation(expected: Operation) {
        synchronized(operationLock) {
            if (operation === expected) {
                operation = null
                postStatus(expected.terminalStatus ?: PairingLabUiStatus.FAILED)
            }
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
        val revision = statusRevision.incrementAndGet()
        mainHandler.post {
            if (!closed.get() && statusRevision.get() == revision) ui.onStatus(status)
        }
    }

    private fun parseProfileId(value: String): ProfileId = when (val result = ProfileId.parse(value)) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> error("Invalid internal debug profile id")
    }

    private fun requireDebugBuild() {
        check(org.kryptopass.android.BuildConfig.DEBUG) { "Pairing lab is debug-only" }
    }

    private data class Operation(
        val finished: AtomicBoolean = AtomicBoolean(false),
        val cancellation: PairingLabCancellation = PairingLabCancellation(),
        var terminalStatus: PairingLabUiStatus? = null,
        @Volatile var transport: DebugConnectableTransport? = null,
        @Volatile var pendingApproval: CompletableFuture<LocalDecision>? = null,
        @Volatile var uiApproval: CompletableFuture<LocalDecision>? = null,
    )

    companion object {
        private const val SESSION_TIMEOUT_MS = 120_000L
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
        val store = DebugPairingIdentityStore(context)
        val identityResult = store.resetInstrumentedTestProfile(profile)
        val trustReset = DebugTrustRepository.resetInstrumentedTest(context, profile)
        return identityResult is SecurityResult.Success && trustReset
    }
}
