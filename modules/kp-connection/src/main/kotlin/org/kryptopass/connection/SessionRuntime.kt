package org.kryptopass.connection

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import okio.ByteString
import org.kryptopass.devices.DeviceConnectionState
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDirectory
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.DeviceName
import org.kryptopass.devices.DeviceRecoveryInfo
import org.kryptopass.devices.DeviceRuntimeMetadata
import org.kryptopass.devices.holding
import org.kryptopass.devices.met
import org.kryptopass.devices.seen
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.net.LanAddress
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.PairingCancellation
import org.kryptopass.peers.PairingClient
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException
import org.kryptopass.peers.TrustRepository
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.protocol.Channel
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.ApprovalCancel
import org.kryptopass.protocol.v1.ApprovalRequest
import org.kryptopass.protocol.v1.ApprovalResponse
import org.kryptopass.protocol.v1.IconsPart
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.RouteAnnouncement
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest
import org.kryptopass.protocol.v1.SyncTrust
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import org.kryptopass.protocol.v1.VaultKeys
import org.kryptopass.sync.SyncRetry
import org.kryptopass.sync.SyncSession
import org.kryptopass.sync.SyncSessionFailure
import org.kryptopass.transport.InternetTransportConfig
import org.kryptopass.transport.LanPeerEndpoint
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.RecoveryRoutePolicy
import org.kryptopass.transport.RecoverySignal
import org.kryptopass.transport.WebRtcTransport

/**
 * One authenticated session of [Controller]: its hello, message loop, Sync, key
 * transfer, approvals and recovery. Lives on the session thread the controller starts.
 */
internal class SessionRuntime(
    private val owner: Controller,
    initialSession: EstablishedSession,
    private val trust: TrustRepository,
    private val directory: DeviceDirectory,
    val generation: Long,
    private val originalLanHost: String?,
    initialAuthenticatedEndpoint: RecoveryEndpoint?,
    recoveringSession: Boolean,
) {
    @Volatile
    private var session = initialSession
    fun connectionInfo(): org.kryptopass.peers.ConnectionInfo? {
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
    private val recoveryTransport = AtomicReference<WebRtcTransport?>(null)
    private val recoveryCancellation = AtomicReference<PairingCancellation?>(null)
    private val networkProbeRequested = AtomicBoolean(false)
    private var recoverySignalRevision = owner.recoverySignal.snapshot().revision
    private val retryRandom = SecureRandom()
    @Volatile
    var keyReceiver: KeyReceiver? = null
        private set
    /** Phone → Desktop sender of this session; enabled only when both hellos announced key transfer. */
    val keySender = KeySender({ owner.outgoingKey.value = it })
    @Volatile
    var keySenderEnabled = false
        private set
    @Volatile
    private var metadataCommitFailed = false
    /** Approvals of the current Noise session; null until both sides advertised approval_version 1. */
    @Volatile
    private var approvalLink: Approvals.Link? = null
    /** Who answered the approvals when this session said hello. */
    private val approvals = owner.approvals
    private val localApprovalVersion = if (approvals != null) Approvals.VERSION else 0
    /** The icons of the current Noise session; null until both sides sync and advertised icons_version 1. */
    private var iconLink: IconLink? = null
    private val icons = owner.icons
    private var hasConnectedOnce = false
    private var recoveryAttempts = 0
    private var recoveryWindowStarted = false
    private var recoveryWindowDeadlineNanos = 0L
    private var recoveringSession = recoveringSession
    private var connectedSince = 0L

    fun isCompleted(): Boolean = completed.get()

    fun supportsContinuousSyncRounds(): Boolean =
        continuousSyncRoundsAvailable && isCurrent() && !completed.get() && request.get() == null

    fun requestSyncRound(): Boolean {
        if (!supportsContinuousSyncRounds()) return false
        pendingSyncRoundRequest.set(true)
        return true
    }

    fun markHumanStopPending(reason: SessionCloseReason = SessionCloseReason.USER_REQUESTED) {
        humanStopRequested.set(true)
        request.compareAndSet(null, reason)
    }

    fun updateDurableEndpoint(endpoint: LanPeerEndpoint) {
        val idHex = deviceIdHex(peerId)
        if (endpoint.mode != DURABLE_MODE || endpoint.deviceIdHint != idHex ||
            !LanAddress.isAllowed(endpoint.host) || endpoint.port !in 1..65535
        ) return
        val lanEndpoint = RecoveryEndpoint(endpoint.host, endpoint.port)
        while (true) {
            val current = recoveryEndpoint.get()
            val state = owner.networkWatch.now()
            if (!RecoveryRoutePolicy.preferLan(current?.isInternetMode == true, true,
                    state.lanAllowed)) return
            if (current == lanEndpoint) return
            if (recoveryEndpoint.compareAndSet(current, lanEndpoint)) {
                owner.recoverySignal.signal()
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
        val byThePerson = reason == SessionCloseReason.USER_REQUESTED || reason == SessionCloseReason.UNPAIRED
        synchronized(metadataTransitionLock) {
            // Set the stop request before writing the disabled tombstone. A racing Hello
            // commit uses this same lock and can never re-enable intent after the stop.
            if (byThePerson) {
                humanStopRequested.set(true)
            }
            if (request.get() == null) {
                newlyRequested = request.compareAndSet(null, reason)
            }
            if (byThePerson) {
                persistenceOk = owner.disableRecoveryIntent(peerId, here = true)
                if (!persistenceOk) {
                    metadataCommitFailed = true
                    synchronized(owner.operationLock) { owner.blockedDurablePeerIds += deviceIdHex(peerId) }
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
        if (!persistenceOk) owner.postStatus(PairingStatus.TRUST_ERROR)
        keyReceiver?.cancelForSessionStop()
        if (!newlyRequested && request.get() == null && completed.get()) return persistenceOk
        recoveryCancellation.get()?.cancel()
        recoveryTransport.get()?.cancel()
        owner.recoverySignal.signal()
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
                // The indicator learns now that this session is gone; a recovered one says
                // hello again and marks it connected.
                owner.syncActivity.sessionInterrupted(result.reason.name)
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
            owner.recoveryLog("session_end", "${result.status.name}_${result.reason.name}")
            if (hasConnectedOnce) {
                val at = System.currentTimeMillis()
                owner.cards.note { it.seen(peerId, at) }
            }
            owner.syncActivity.sessionEnded(result.reason.name)
            if (result.recoveryTrigger == null) {
                result.closeReason?.let(::sendClose)
            }
            session.close()
            directory.updateConnectionState(
                peerIdBytes,
                generation,
                DeviceConnectionState(result.status, result.reason),
            )
            // Before it counts as ended: linking again has to go after this.
            if (result.reason == DeviceDisconnectReason.UNPAIRED && request.get() == null) {
                android.util.Log.i("KryptoPassPairing", "A paired device removed this one; forgetting it here")
                owner.forgetting.theyLeft(peerId)
            }
            completed.set(true)
            synchronized(owner.operationLock) {
                if (owner.activeSession === this) {
                    owner.activeSession = null
                    if (owner.operation == null) owner.postStatus(
                        if (result.status == DeviceConnectionStatus.FAILURE) PairingStatus.CONNECTION_ERROR
                        else PairingStatus.CLOSED,
                    )
                }
                if (result.reason == DeviceDisconnectReason.TRUST_REVOKED ||
                    result.reason == DeviceDisconnectReason.UNPAIRED ||
                    result.reason == DeviceDisconnectReason.PROTOCOL_ERROR || metadataCommitFailed
                ) {
                    owner.blockedDurablePeerIds += deviceIdHex(peerId)
                }
            }
            if (metadataCommitFailed || result.reason == DeviceDisconnectReason.TRUST_REVOKED) {
                owner.postStatus(PairingStatus.TRUST_ERROR)
            }
            if (!owner.closed.get() && !humanStopRequested.get()) {
                owner.mainHandler.post { if (!owner.closed.get()) owner.resumeConnections() }
            }
            // Device ids are public and remain usable by a retained, now-inactive handle.
        }
    }

    private fun runCurrentSession(): Termination {
        val helloDeadline = deadlineAfter(System.nanoTime(), HELLO_TIMEOUT_NANOS)
        continuousSyncRoundsAvailable = false
        pendingSyncRoundRequest.set(false)
        var syncWanted = false
        try { syncWanted = owner.vaultSync.enabled(peerId) } catch (_: Exception) { return protocolFailure() }
        // Without any private key Sync does not start: no engine, no SyncHello, no store writes.
        // The session renegotiates once a key appears.
        val pausedNoKeys = syncWanted && owner.keys.fingerprints().isEmpty()
        // Nor without the vault: the session stays for everything else. It is borrowed for as long as this lasts.
        val turn = if (pausedNoKeys) null else try {
            owner.vaultSync.borrow(peerId) { requestDisconnect(SessionCloseReason.SUPERSEDED) }
        } catch (_: Exception) {
            return protocolFailure()
        }
        val binding = (turn as? VaultTurn.Lent)?.binding
        if (binding != null) owner.syncBindings[peerId] = binding
        return try {
            runBorrowing(helloDeadline, syncWanted, pausedNoKeys, turn is VaultTurn.Away, binding)
        } finally {
            if (binding != null) owner.syncBindings.remove(peerId, binding)
            turn?.close()
        }
    }

    private fun runBorrowing(
        helloDeadline: Long,
        syncWanted: Boolean,
        pausedNoKeys: Boolean,
        pausedNoVault: Boolean,
        syncBinding: SyncBinding?,
    ): Termination {
        val syncPaused = pausedNoKeys || pausedNoVault
        if (syncBinding == null) owner.syncProgressByPeer.remove(peerId)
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
        var keyTransfer: KeyReceiver? = null
        var localSyncVersion = 0
        var localSyncRoundsVersion = 0
        return try {
            request.get()?.let { reason ->
                return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(reason), reason)
            }
            val localId = session.localDeviceId()
            try {
                keyTransfer = if (owner.keyTransferReceiverReady()) {
                    var created: KeyReceiver? = null
                    created = KeyReceiver(
                        keys = owner.keys,
                        peer = peerId,
                        generation = generation,
                        scope = owner.scope,
                        isCurrent = { created?.let(::ownsKeyReceiver) == true },
                        publish = { _, snapshot ->
                            created?.let { transfer -> owner.publishIncomingKey(this, transfer, snapshot) }
                        },
                        enableSync = { key ->
                            // First: on without a certificate, it would say that it syncs and nothing would be accepted.
                            check(owner.vaultSync.certify(key) is KeyAnswer.Done) { "not_certified" }
                            owner.vaultSync.enable(peerId)
                        },
                        onSyncReady = { owner.renewSessionForSync(this) },
                    )
                    keyReceiver = created
                    owner.clearIncomingKey(this)
                    created
                } else {
                    keyReceiver = null
                    owner.clearIncomingKey(this)
                    null
                }
                syncSession = syncBinding?.let { binding ->
                    val peerDeviceId = expectedPeer.deviceId()
                    try {
                        SyncSession(
                            SyncSession.Binding(
                                store = binding.store,
                                trust = binding.trust,
                                keyTrust = binding.keyTrust,
                                localDeviceId = ByteString.of(*localId),
                                authenticatedPeerDeviceId = ByteString.of(*peerDeviceId),
                                expectedPeerIdentity = syncPublicIdentity(expectedPeer),
                                keys = binding.keys,
                            ),
                        )
                    } finally {
                        peerDeviceId.fill(0)
                    }
                }
                localSyncVersion = if (syncSession != null) SyncSession.SYNC_VERSION else 0
                localSyncRoundsVersion = if (syncSession != null) CONTINUOUS_SYNC_ROUNDS_VERSION else 0
                syncSession?.let {
                    if (owner.syncBindings[peerId] === syncBinding) owner.syncProgressByPeer[peerId] = it.progress()
                }
                session.sendMessage(
                    MessageType.MESSAGE_TYPE_SESSION_HELLO,
                    SessionHello(
                        session_version = SESSION_VERSION,
                        device_id = ByteString.of(*localId),
                        reconnect_port = 0,
                        // One capability covers both directions, so it is advertised whenever
                        // either one can work on this device.
                        synthetic_key_transfer_version = if (keyTransfer != null || owner.canSendVaultKey()) {
                            KeySender.CAPABILITY_VERSION
                        } else 0,
                        sync_version = localSyncVersion,
                        sync_rounds_version = localSyncRoundsVersion,
                        vault_keys_version = VAULT_KEYS_VERSION,
                        approval_version = localApprovalVersion,
                        key_transfer_unavailable_reason = if (keyTransfer != null || owner.canSendVaultKey()) 0
                        else owner.keyTransferUnavailableReason(),
                        device_name = owner.cards.greetingName(owner.phoneName),
                        icons_version = if (syncSession != null && icons != null) IconExchange.VERSION else 0,
                    ),
                    SESSION_IO_TIMEOUT_MS,
                )
                announceHostedRoom()
            } finally {
                localId.fill(0)
            }
            runLoop(
                helloDeadline, syncSession, localSyncVersion, localSyncRoundsVersion, syncBinding, keyTransfer,
                syncWanted = syncWanted, syncPaused = syncPaused, keysHeldAtStart = !pausedNoKeys,
            )
        } catch (_: TrustStoreException) {
            Termination(
                DeviceConnectionStatus.DISCONNECTED,
                DeviceDisconnectReason.TRUST_REVOKED,
                SessionCloseReason.TRUST_REVOKED,
            )
        } catch (error: PairingTransportException) {
            transportTermination(error.error)
        } catch (error: PairingException) {
            when (error.code) {
                PairingErrorCode.CANCELLED -> requestedTermination()
                PairingErrorCode.IDENTITY_MISMATCH,
                PairingErrorCode.TRUST_FAILURE -> Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.TRUST_REVOKED,
                    SessionCloseReason.TRUST_REVOKED,
                )
                PairingErrorCode.PROTOCOL -> Termination(
                    DeviceConnectionStatus.FAILURE,
                    DeviceDisconnectReason.PROTOCOL_ERROR,
                    SessionCloseReason.PROTOCOL_ERROR,
                )
                PairingErrorCode.TRANSPORT,
                PairingErrorCode.TIMEOUT,
                PairingErrorCode.CLOSED -> {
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
            // Open approvals die with the session: notifications go, nothing is answered late.
            approvalLink?.close("session_end")
            approvalLink = null
            iconLink?.close()
            iconLink = null
            keyTransfer?.close()
            if (keyReceiver === keyTransfer) keyReceiver = null
            keySender.disconnected()
            keySenderEnabled = false
            continuousSyncRoundsAvailable = false
            pendingSyncRoundRequest.set(false)
            syncSession?.let {
                it.close()
                if (owner.syncBindings[peerId] === syncBinding) {
                    owner.syncProgressByPeer[peerId] = it.progress()
                } else {
                    owner.syncProgressByPeer.remove(peerId)
                }
            }
            owner.remoteSyncVersions.remove(peerId)
        }
    }

    /** Engine and binding created mid-session by an adoption; closed with the session. */

    private fun transportTermination(error: PairingTransportError): Termination {
        request.get()?.let { return Termination(DeviceConnectionStatus.DISCONNECTED, disconnectReason(it), it) }
        if (error == PairingTransportError.CANCELLED) {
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
            request.get() == null && !owner.closed.get()

    private fun runLoop(
        helloDeadline: Long,
        initialSyncSession: SyncSession?,
        localSyncVersion: Int,
        localSyncRoundsVersion: Int,
        initialSyncBinding: SyncBinding?,
        keyTransfer: KeyReceiver?,
        syncWanted: Boolean,
        syncPaused: Boolean,
        keysHeldAtStart: Boolean,
    ): Termination {
        var syncSession = initialSyncSession
        var syncBinding = initialSyncBinding
        var negotiatedRemoteSyncVersion = 0
        var negotiatedContinuous = false
        var pendingWaitStart = 0L
        var nextTrustCheck = deadlineAfter(System.nanoTime(), TRUST_CHECK_INTERVAL_NANOS)
        var connected = false
        var keyTransferNegotiated = false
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
        var remoteApprovalVersion = 0

        /** Sends one queued approval answer on this session; its passphrase copy is wiped after. */
        fun sendApprovalPending(): Boolean {
            val link = approvalLink ?: return false
            val pending = link.poll() ?: return false
            try {
                session.sendMessage(
                    MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE,
                    ApprovalResponse(
                        request_id = ByteString.of(*pending.requestId),
                        decision = pending.decision,
                        passphrase = pending.passphrase?.let { ByteString.of(*it) } ?: ByteString.EMPTY,
                    ),
                    SESSION_IO_TIMEOUT_MS,
                )
                android.util.Log.i("KryptoPassApproval", "Approval: response sent decision=${pending.decision}")
            } finally {
                pending.wipe()
            }
            return true
        }

        /** Sends the held-private-key fingerprints when they differ from what the peer last received. */
        fun sendVaultKeysIfChanged() {
            if (remoteVaultKeysVersion < 1) return
            val current = owner.heldPrivateKeyFingerprints()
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
                if (owner.syncBindings[peerId] === syncBinding) {
                    val progress = it.progress()
                    owner.syncProgressByPeer[peerId] = progress
                    owner.syncActivity.progress(progress)
                    if (progress != loggedSyncProgress || it.phaseName != loggedSyncPhase) {
                        android.util.Log.i("KryptoPassSync", "Progress ${it.diagnostics()}")
                        loggedSyncProgress = progress
                        loggedSyncPhase = it.phaseName
                    }
                } else {
                    owner.syncProgressByPeer.remove(peerId)
                    owner.syncActivity.syncStopped()
                }
            }
        }

        // After a failure Sync waits and starts again on this connection when both sides run
        // continuous rounds; otherwise it stays off. Only a revoked peer ends the session.
        var syncSuspended = false
        val syncRetry = SyncRetry()
        fun suspendSyncOrTerminate(failure: SyncSessionFailure?): Termination? {
            if (failure == SyncSessionFailure.UNTRUSTED_PEER) return failedSyncTermination(failure)
            if (!syncSuspended) {
                android.util.Log.w("KryptoPassSync", "Sync failed; suspended for this session failure=${failure?.name} ${syncSession?.diagnostics().orEmpty()}")
                owner.syncActivity.failed(failure?.name ?: "UNKNOWN")
                publishSyncProgress()
                syncSuspended = true
                continuousSyncRoundsAvailable = false
                if (negotiatedContinuous) {
                    val wait = syncRetry.failed(System.nanoTime())
                    android.util.Log.i("KryptoPassSync", "Sync starts again in ${wait}s")
                }
            }
            return null
        }

        fun resumeSync(): Termination? {
            val engine = syncSession ?: return null
            syncRetry.resumed()
            syncSuspended = false
            engine.restart()
            android.util.Log.i("KryptoPassSync", "Sync starting again ${engine.diagnostics()}")
            if (engine.state == SyncSession.State.FAILED) return suspendSyncOrTerminate(engine.failureCode)
            continuousSyncRoundsAvailable = true
            publishSyncProgress()
            return null
        }

        fun sendKeyPending(): Boolean {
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
                is SyncHello -> "keys=${payload.keys.size} certificates=${payload.certificates.size}"
                is SyncTrust -> "page=${payload.page_index} certificates=${payload.certificates.size} revocations=${payload.revocations.size}"
                is SyncManifest -> "page=${payload.page_index} last=${payload.last_page} heads=${payload.heads.size}"
                is SyncRequest -> "revisions=${payload.wanted.size}"
                is SyncChunk -> "chunk=${payload.chunk_index} chunks=${payload.chunk_count} bytes=${payload.data_.size}"
                is SyncAck -> "status=${payload.status.name}"
                else -> ""
            }
            android.util.Log.d("KryptoPassSync", "$direction type=${type.name} $details ${syncSession?.diagnostics().orEmpty()}")
        }

        /** The last of all: everything else can wait less than an icon. */
        fun sendIconsPending(): Termination? {
            iconLink?.poll()?.let { session.sendMessage(MessageType.MESSAGE_TYPE_ICONS_PART, it, SESSION_IO_TIMEOUT_MS) }
            return null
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
            if (sendApprovalPending()) return null
            if (sendKeyPending()) return null
            if (syncSuspended) return sendIconsPending()
            val engine = syncSession ?: return null
            engine.tick()
            if (engine.state == SyncSession.State.COMPLETE) syncRetry.roundFinished()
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
                return null
            }
            return sendIconsPending()
        }

        while (true) {
            var sentOutboundFrame = false
            request.get()?.let { reason ->
                runCatching { sendKeyPending() }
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
                // Never while a key import/transfer, a removal or another operation is running: it
                // must finish its challenge and receipt first; the next check then renegotiates.
                val keyWorkRunning = keyTransfer?.inProgress == true || keySender.active ||
                    synchronized(owner.operationLock) { owner.operation != null }
                if (connected && syncWanted && !keyWorkRunning &&
                    owner.keys.fingerprints().isNotEmpty() != keysHeldAtStart
                ) {
                    android.util.Log.i("KryptoPassSync", "Key availability changed; renegotiating session")
                    return Termination(
                        DeviceConnectionStatus.DISCONNECTED,
                        disconnectReason(SessionCloseReason.SUPERSEDED),
                        SessionCloseReason.SUPERSEDED,
                    )
                }
            }
            if (connected && syncRetry.isWaiting && syncRetry.isDue(System.nanoTime())) {
                resumeSync()?.let { return it }
            }
            val ticking = syncSession
            if (connected && ticking != null && !syncSuspended) {
                if (owner.syncBindings[peerId] !== syncBinding) return requestedTermination()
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
            if (connected && !sentOutboundFrame && sendApprovalPending()) {
                sentOutboundFrame = true
            }
            if (connected && !sentOutboundFrame && sendKeyPending()) {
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
                owner.recoveryLog("heartbeat", if (probeRequested) "network_change" else "interval")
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
            if (connected && iconLink?.hasPendingOutput == true) {
                waitNanos = minRemaining(waitNanos, deadlineAfter(currentTime, SYNC_OUTBOUND_POLL_NANOS), currentTime)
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
            val isKeyChunk = decoded.messageType == MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK
            val isDataPiece = isSyncChunk || isKeyChunk || decoded.messageType == MessageType.MESSAGE_TYPE_ICONS_PART
            val isSyncControl = when (decoded.messageType) {
                MessageType.MESSAGE_TYPE_SYNC_HELLO, MessageType.MESSAGE_TYPE_SYNC_TRUST,
                MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
                MessageType.MESSAGE_TYPE_SYNC_REQUEST, MessageType.MESSAGE_TYPE_SYNC_COMMIT,
                MessageType.MESSAGE_TYPE_SYNC_ACK, MessageType.MESSAGE_TYPE_SYNC_ACK -> true
                else -> false
            }
            if (decoded.channel == Channel.DATA) {
                if (!isDataPiece || !dataRateLimiter.allow(now)) return protocolFailure()
            } else if (isDataPiece || !(if (isSyncControl) syncRateLimiter else rateLimiter).allow(now)) {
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
                    val announced = DeviceName.of(hello.device_name)
                    val metAt = System.currentTimeMillis()
                    owner.cards.note { it.met(peerId, announced, metAt) }
                    val continuousRoundsNegotiated = syncSession != null &&
                        localSyncVersion == SyncSession.SYNC_VERSION && hello.sync_version == SyncSession.SYNC_VERSION &&
                        localSyncRoundsVersion == CONTINUOUS_SYNC_ROUNDS_VERSION &&
                        hello.sync_rounds_version == CONTINUOUS_SYNC_ROUNDS_VERSION
                    negotiatedRemoteSyncVersion = hello.sync_version
                    owner.remoteSyncVersions[peerId] = hello.sync_version
                    negotiatedContinuous = continuousRoundsNegotiated
                    if (continuousRoundsNegotiated && syncSession?.enableContinuousRounds() == false) {
                        return protocolFailure()
                    }
                    keyTransferNegotiated = (keyTransfer != null || owner.canSendVaultKey()) &&
                        hello.synthetic_key_transfer_version == KeySender.CAPABILITY_VERSION
                    keySenderEnabled = keyTransferNegotiated
                    android.util.Log.i(
                        "KryptoPassKeySend",
                        "Key transfer negotiated=$keyTransferNegotiated receiver=${keyTransfer != null} sender=$keySenderEnabled",
                    )
                    android.util.Log.i("KryptoPassSync", "Negotiated local_version=$localSyncVersion remote_version=${hello.sync_version} continuous=$continuousRoundsNegotiated")
                    owner.syncActivity.sessionConnected(
                        syncSession != null && hello.sync_version == SyncSession.SYNC_VERSION,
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
                        synchronized(owner.operationLock) {
                            if (request.get() != null || humanStopRequested.get() || owner.activeSession !== this) {
                                return requestedTermination()
                            }
                            if (!persistAuthenticatedRecoveryRoute(hello.reconnect_port)) {
                                if (request.get() != null || humanStopRequested.get() || owner.activeSession !== this) {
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
                    remoteApprovalVersion = hello.approval_version
                    if (localApprovalVersion >= Approvals.VERSION && remoteApprovalVersion >= Approvals.VERSION) {
                        approvalLink?.close("replaced")
                        approvalLink = approvals?.open(deviceIdHex(peerId))
                    }
                    android.util.Log.i("KryptoPassApproval", "Approval: negotiated local=$localApprovalVersion remote=$remoteApprovalVersion")
                    val iconsHere = icons?.takeIf { syncSession != null && hello.sync_version == SyncSession.SYNC_VERSION && hello.icons_version == IconExchange.VERSION }
                    val iconKeys = syncBinding?.keys
                    if (iconsHere != null && iconKeys != null) iconLink = IconLink(iconsHere, iconKeys.toSet())
                    android.util.Log.i("KryptoPassIcons", "Negotiated=${iconLink != null} remote=${hello.icons_version}")
                    owner.startDurableRecoveryDiscovery()
                    if (notifyReconnected && request.get() == null && !humanStopRequested.get()) {
                        owner.postStatus(PairingStatus.RECONNECTED)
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
                MessageType.MESSAGE_TYPE_ROUTE_ANNOUNCEMENT -> {
                    val route = decoded.payload as? RouteAnnouncement
                    if (!connected || route == null) return protocolFailure()
                    persistAnnouncedInternetRoute(route)
                }
                MessageType.MESSAGE_TYPE_VAULT_KEYS -> {
                    // Validated by the codec. It is only shown: this phone never acts on the peer's list.
                    val held = decoded.payload as? VaultKeys
                    if (!connected || remoteVaultKeysVersion < 1 || held == null) return protocolFailure()
                    val fingerprints = held.openpgp_fingerprints.map { fingerprintHex(it.toByteArray()) }
                    owner.cards.note { it.holding(peerId, fingerprints) }
                }
                MessageType.MESSAGE_TYPE_APPROVAL_REQUEST -> {
                    val link = approvalLink
                    val approval = decoded.payload as? ApprovalRequest
                    if (!connected || remoteApprovalVersion < Approvals.VERSION || link == null || approval == null) {
                        android.util.Log.w(
                            "KryptoPassApproval",
                            "Approval: request outside a negotiated session connected=$connected remote=$remoteApprovalVersion",
                        )
                        return protocolFailure()
                    }
                    val outcome = link.request(approval)
                    android.util.Log.i("KryptoPassApproval", "Approval: request received kind=${approval.kind} outcome=$outcome")
                }
                MessageType.MESSAGE_TYPE_APPROVAL_CANCEL -> {
                    val link = approvalLink
                    val cancel = decoded.payload as? ApprovalCancel
                    if (!connected || remoteApprovalVersion < Approvals.VERSION || link == null || cancel == null) {
                        return protocolFailure()
                    }
                    val id = cancel.request_id.toByteArray()
                    try {
                        link.cancelled(id)
                    } finally {
                        id.fill(0)
                    }
                }
                MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE -> {
                    // The phone never asks, so every response names an unknown request: ignored.
                    if (!connected || remoteApprovalVersion < Approvals.VERSION) return protocolFailure()
                    android.util.Log.i("KryptoPassApproval", "Approval: response for unknown request ignored")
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
                    owner.recoveryLog("remote_close", closeReason?.name ?: "UNKNOWN")
                    return when (close.reason) {
                        SessionCloseReason.USER_REQUESTED.wireValue -> {
                            if (!disableIntentForRemoteUserRequest()) {
                                metadataCommitFailed = true
                                synchronized(owner.operationLock) { owner.blockedDurablePeerIds += deviceIdHex(peerId) }
                            }
                            Termination(
                                DeviceConnectionStatus.DISCONNECTED,
                                DeviceDisconnectReason.REMOTE_CLOSED,
                            )
                        }
                        SessionCloseReason.UNPAIRED.wireValue -> {
                            // Written first, so it stays disconnected even if the app ends before forgetting it.
                            if (!disableIntentForRemoteUserRequest()) metadataCommitFailed = true
                            Termination(
                                DeviceConnectionStatus.DISCONNECTED,
                                DeviceDisconnectReason.UNPAIRED,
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
                    if (!connected || !keyTransferNegotiated) return protocolFailure()
                    val offer = decoded.payload as? SyntheticKeyOffer ?: return protocolFailure()
                    val transfer = keyTransfer
                    // One operation per session across both directions (docs/key-transfer.md).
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
                            awaited = owner.awaitedKeySender.value == peerId,
                        )
                    ) return protocolFailure()
                }
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> {
                    if (!connected || !keyTransferNegotiated) return protocolFailure()
                    val transfer = keyTransfer ?: return protocolFailure()
                    val chunk = decoded.payload as? SyntheticKeyChunk ?: return protocolFailure()
                    if (!transfer.onChunk(chunk)) return protocolFailure()
                }
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE -> {
                    if (!connected || !keyTransferNegotiated) return protocolFailure()
                    val transfer = keyTransfer ?: return protocolFailure()
                    val complete = decoded.payload as? SyntheticKeyComplete ?: return protocolFailure()
                    transfer.onComplete(complete)?.let { abort ->
                        session.sendMessage(abort.type, abort.payload, SESSION_IO_TIMEOUT_MS)
                    }
                }
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> {
                    if (!connected || !keyTransferNegotiated) return protocolFailure()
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
                MessageType.MESSAGE_TYPE_ICONS_PART -> {
                    val link = iconLink
                    val part = decoded.payload as? IconsPart
                    if (!connected || link == null || part == null || !link.take(part)) return protocolFailure()
                }
                MessageType.MESSAGE_TYPE_SYNC_HELLO,
                MessageType.MESSAGE_TYPE_SYNC_TRUST,
                MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
                MessageType.MESSAGE_TYPE_SYNC_REQUEST,
                MessageType.MESSAGE_TYPE_SYNC_CHUNK,
                MessageType.MESSAGE_TYPE_SYNC_COMMIT,
                MessageType.MESSAGE_TYPE_SYNC_ACK -> {
                    if (!connected) return protocolFailure()
                    // Paused: a late peer message is ignored, never answered.
                    if (syncSession == null && syncWanted && syncPaused) continue
                    val engine = syncSession ?: return protocolFailure()
                    // The peer started again: answer without waiting more.
                    if (syncRetry.isWaiting && decoded.messageType == MessageType.MESSAGE_TYPE_SYNC_HELLO &&
                        syncRetry.hearsPeer(System.nanoTime())
                    ) {
                        resumeSync()?.let { return it }
                    }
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
        owner.disableRecoveryIntent(peerId, here = false)
    }

    /**
     * The peer's Internet room, announced inside this authenticated session (LAN included), so
     * a phone paired at home can reconnect from outside. Routing only; Noise still authenticates.
     * A bad value is dropped and logged, never fatal: the session itself stays valid.
     */
    /**
     * Tells the peer which room this phone holds for it, on any carrier, so it can dial
     * this phone over the Internet later. Same message Desktop sends; never fatal.
     */
    private fun announceHostedRoom() {
        val room = owner.hostedRoomFor(deviceIdHex(peerId))
        if (room == null) {
            android.util.Log.i("KryptoPassRecovery", "phase=route_announce sent=false reason=no_room")
            return
        }
        val roomBytes = runCatching { ByteString.Companion.run { room.roomHex.decodeHex() } }.getOrNull()
        if (roomBytes == null || roomBytes.size != 32 || !InternetTransportConfig.isValidRelayOrigin(room.relayOrigin)) {
            android.util.Log.w("KryptoPassRecovery", "phase=route_announce sent=false reason=invalid_room")
            return
        }
        session.sendMessage(
            MessageType.MESSAGE_TYPE_ROUTE_ANNOUNCEMENT,
            RouteAnnouncement(relay_origin = room.relayOrigin, room = roomBytes),
            SESSION_IO_TIMEOUT_MS,
        )
        android.util.Log.i("KryptoPassRecovery", "phase=route_announce sent=true relay=${room.relayOrigin}")
    }

    private fun persistAnnouncedInternetRoute(route: RouteAnnouncement) {
        synchronized(metadataTransitionLock) {
            if (humanStopRequested.get() || !isCurrent()) {
                android.util.Log.i("KryptoPassRecovery", "phase=route_announcement reason=session_not_current")
                return
            }
            val roomHex = route.room.hex()
            if (route.room.size != 32 || roomHex.all { it == '0' } ||
                !InternetTransportConfig.isValidRelayOrigin(route.relay_origin)
            ) {
                android.util.Log.w("KryptoPassRecovery", "phase=route_announcement reason=invalid_route")
                return
            }
            val localId = session.localDeviceId()
            try {
                val record = RecoveryRoute(
                    remoteDeviceIdHex = deviceIdHex(peerId),
                    localDeviceIdHex = with(owner) { localId.toLowerHex() },
                    host = "",
                    port = 0,
                    enabled = true,
                    relayOrigin = route.relay_origin,
                    roomHex = roomHex,
                )
                val saved = owner.recoveryMetadata.saveInternet(record)
                android.util.Log.i("KryptoPassRecovery", "phase=route_announcement saved=$saved")
            } finally {
                localId.fill(0)
            }
        }
    }

    /** Only a Noise-authenticated SessionHello may commit routing metadata. */
    private fun persistAuthenticatedRecoveryRoute(reconnectPort: Int): Boolean =
        synchronized(metadataTransitionLock) {
            if (request.get() != null || humanStopRequested.get() || !isCurrent()) return@synchronized false
            val localId = session.localDeviceId()
            try {
                val localHex = with(owner) { localId.toLowerHex() }
                val remoteHex = deviceIdHex(peerId)
                val endpoint = RecoveryRoutePolicy.authenticated(
                    handshake = authenticatedEndpoint.get(),
                    lanHost = originalLanHost,
                    announcedPort = reconnectPort,
                )?.takeIf(::isValidRecoveryEndpoint)
                val record = RecoveryRoute(
                    remoteDeviceIdHex = remoteHex,
                    localDeviceIdHex = localHex,
                    host = endpoint?.host.orEmpty(),
                    port = endpoint?.port ?: 0,
                    enabled = true,
                    relayOrigin = endpoint?.relayOrigin,
                    roomHex = endpoint?.roomHex,
                )
                if (!owner.recoveryMetadata.save(record)) return@synchronized false
                recoveryEndpoint.set(endpoint)
                synchronized(owner.operationLock) {
                    owner.resumeRequested = true
                    owner.autoTriedEndpointKeys.removeAll { it.startsWith("$remoteHex|") }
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

    private fun isCurrent(): Boolean = synchronized(owner.operationLock) {
        owner.activeSession === this && owner.activeSession?.generation == generation
    }

    fun ownsKeyReceiver(transfer: KeyReceiver): Boolean =
        keyReceiver === transfer && isCurrent() && request.get() == null &&
            !humanStopRequested.get() && !completed.get()

    private fun disconnectReason(reason: SessionCloseReason): DeviceDisconnectReason = when (reason) {
        SessionCloseReason.USER_REQUESTED -> DeviceDisconnectReason.USER_REQUESTED
        SessionCloseReason.APP_CLOSING -> DeviceDisconnectReason.APP_CLOSING
        SessionCloseReason.SUPERSEDED -> DeviceDisconnectReason.SUPERSEDED
        SessionCloseReason.TRUST_REVOKED -> DeviceDisconnectReason.TRUST_REVOKED
        SessionCloseReason.PROTOCOL_ERROR -> DeviceDisconnectReason.PROTOCOL_ERROR
        SessionCloseReason.UNPAIRED -> DeviceDisconnectReason.UNPAIRED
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
        // The status enum only says CONNECTING; the device snapshot carries RECONNECTING.
        owner.postStatus(PairingStatus.CONNECTING)

        while (request.get() == null && !owner.closed.get()) {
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
            val signalSnapshot = owner.recoverySignal.snapshot()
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
            owner.recoveryLog(
                "session_backoff",
                if (eventBeforeBackoff) "network_change" else "scheduled",
            )
            if (!waitUntil(retryAtNanos, recoveryWindowDeadlineNanos, signalSnapshot.revision, requiresInternet)) {
                return if (request.get() != null || owner.closed.get()) {
                    requestedRecoveryTermination()
                } else {
                    RecoveryResult(termination = trustRevokedTermination())
                }
            }
            if (request.get() != null || owner.closed.get()) return requestedRecoveryTermination()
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
            recoverySignalRevision = owner.recoverySignal.snapshot().revision
            val attemptStartedAt = System.nanoTime()
            when (val result = reconnectOnce(endpoint, timeoutMillis)) {
                is ReconnectAttemptResult.Success -> {
                    owner.recoveryLog("session_attempt", "connected", System.nanoTime() - attemptStartedAt)
                    // This endpoint has completed a fresh Noise handshake. A TXT result may
                    // guide this attempt, but is never saved unless it is the exact route used.
                    authenticatedEndpoint.set(result.endpoint)
                    return RecoveryResult(session = result.session)
                }
                is ReconnectAttemptResult.Stop -> {
                    owner.recoveryLog("session_attempt", "stopped", System.nanoTime() - attemptStartedAt)
                    return RecoveryResult(termination = result.termination)
                }
                ReconnectAttemptResult.Retry -> {
                    owner.recoveryLog("session_attempt", "retry", System.nanoTime() - attemptStartedAt)
                    if (request.get() != null) return requestedRecoveryTermination()
                }
            }
        }
        return requestedRecoveryTermination()
    }

    private fun reconnectOnce(endpoint: RecoveryEndpoint, timeoutMillis: Long): ReconnectAttemptResult {
        if (timeoutMillis <= 0L) return ReconnectAttemptResult.Retry
        val attemptDeadlineNanos = deadlineAfter(System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(timeoutMillis))
        var transport: WebRtcTransport? = null
        var identity: DeviceIdentity? = null
        var sessionId: ByteArray? = null
        var pendingEstablished: EstablishedSession? = null
        var transferred = false
        var proving = false
        val cancellation = PairingCancellation()
        try {
            if (request.get() != null) {
                return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
            }
            identity = (owner.identities.read() as? OwnIdentity.Ready)?.identity
                ?: throw PairingException(PairingErrorCode.TRUST_FAILURE)
            if (!owner.trustMatchesExact(checkNotNull(identity), trust, expectedPeer)) {
                throw PairingException(PairingErrorCode.TRUST_FAILURE)
            }
            if (request.get() != null) {
                return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
            }
            owner.ensureEndpointPolicy(endpoint)
            val attemptTransport = if (endpoint.isInternetMode) {
                val localId = checkNotNull(identity).publicIdentity().deviceId()
                val roomId = decodeLowerHex(checkNotNull(endpoint.roomHex), INTERNET_ROOM_BYTES)
                    ?: throw PairingException(PairingErrorCode.PROTOCOL)
                try {
                    WebRtcTransport.forInternetReconnect(
                        owner.appContext,
                        checkNotNull(endpoint.relayOrigin),
                        roomId,
                        localId,
                    )
                } finally {
                    localId.fill(0)
                    roomId.fill(0)
                }
            } else {
                val localId = checkNotNull(identity).publicIdentity().deviceId()
                try {
                    WebRtcTransport.forDurableReconnect(
                        owner.appContext,
                        endpoint.host,
                        endpoint.port,
                        localId,
                    )
                } finally {
                    localId.fill(0)
                }
            }
            if (!endpoint.isInternetMode) owner.prepareLanPolicy(attemptTransport, endpoint.host)
            transport = attemptTransport
            recoveryTransport.set(attemptTransport)
            recoveryCancellation.set(cancellation)
            if (request.get() != null) {
                return ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
            }
            if (endpoint.isInternetMode) {
                owner.prepareInternetIce(attemptTransport, checkNotNull(identity)) {
                    request.get() != null || owner.closed.get()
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
            proving = true
            val established = PairingClient(checkNotNull(identity)).reconnect(
                expectedPeer = expectedPeer,
                sessionId = checkNotNull(sessionId),
                transport = attemptTransport,
                trust = trust,
                cancellation = cancellation,
                timeoutMillis = clientTimeout,
            )
            proving = false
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
            owner.ensurePersistedTrustMatches(trust, expectedPeer)
            transferred = true
            pendingEstablished = null
            return ReconnectAttemptResult.Success(established, endpoint)
        } catch (error: PairingTransportException) {
            return if (error.error == PairingTransportError.CANCELLED) {
                ReconnectAttemptResult.Stop(requestedRecoveryTermination().termination!!)
            } else {
                ReconnectAttemptResult.Retry
            }
        } catch (error: PairingException) {
            if (proving && error.code.notProven) {
                // Whoever answered there: this session ends, and the device is looked for elsewhere.
                owner.doubt(deviceIdHex(peerId), endpoint)
                return ReconnectAttemptResult.Stop(
                    Termination(DeviceConnectionStatus.FAILURE, DeviceDisconnectReason.TRANSPORT_ERROR),
                )
            }
            return when (error.code) {
                PairingErrorCode.IDENTITY_MISMATCH,
                PairingErrorCode.TRUST_FAILURE -> ReconnectAttemptResult.Stop(Termination(
                    DeviceConnectionStatus.DISCONNECTED,
                    DeviceDisconnectReason.TRUST_REVOKED,
                    SessionCloseReason.TRUST_REVOKED,
                ))
                PairingErrorCode.PROTOCOL,
                PairingErrorCode.CRYPTO,
                PairingErrorCode.REMOTE_ABORTED -> ReconnectAttemptResult.Stop(Termination(
                    DeviceConnectionStatus.FAILURE,
                    DeviceDisconnectReason.PROTOCOL_ERROR,
                    SessionCloseReason.PROTOCOL_ERROR,
                ))
                PairingErrorCode.CANCELLED,
                PairingErrorCode.CLOSED -> ReconnectAttemptResult.Stop(
                    requestedRecoveryTermination().termination!!,
                )
                PairingErrorCode.TRANSPORT,
                PairingErrorCode.TIMEOUT -> ReconnectAttemptResult.Retry
                else -> ReconnectAttemptResult.Stop(Termination(
                    DeviceConnectionStatus.FAILURE,
                    DeviceDisconnectReason.PROTOCOL_ERROR,
                ))
            }
        } catch (_: TrustStoreException) {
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
        while (request.get() == null && !owner.closed.get()) {
            var now = System.nanoTime()
            if (now - nextTrustCheck >= 0L) {
                if (!trustMatches()) return false
                nextTrustCheck = deadlineAfter(now, TRUST_CHECK_INTERVAL_NANOS)
            }
            val snapshot = owner.recoverySignal.snapshot()
            val action = RecoverySignal.decide(
                snapshot = snapshot,
                requiresInternet = requiresInternet,
                mayContinue = request.get() == null && !owner.closed.get(),
            )
            if (action == RecoverySignal.Action.STOP) return false
            if (snapshot.revision != currentRevision) {
                currentRevision = snapshot.revision
                if (action == RecoverySignal.Action.ATTEMPT) {
                    offlineSince?.let { owner.recoveryLog("session_backoff", "internet_restored", now - it) }
                    return true
                }
            }
            if (action == RecoverySignal.Action.WAIT_FOR_INTERNET && offlineSince == null) {
                offlineSince = now
                owner.recoveryLog("session_backoff", "internet_unavailable")
            }
            val backoffRemaining = deadlineNanos - now
            val recoveryRemaining = recoveryDeadlineNanos - now
            if (recoveryRemaining <= 0L) return true
            if (action == RecoverySignal.Action.ATTEMPT && backoffRemaining <= 0L) return true
            val waitRemaining = when {
                action == RecoverySignal.Action.WAIT_FOR_INTERNET -> recoveryRemaining
                else -> minOf(backoffRemaining.coerceAtLeast(1L), recoveryRemaining)
            }
            now = System.nanoTime()
            val trustRemaining = (nextTrustCheck - now).coerceAtLeast(1L)
            val waitNanos = minOf(waitRemaining, trustRemaining)
            when (owner.recoverySignal.awaitChange(currentRevision, waitNanos).outcome) {
                RecoverySignal.Outcome.CHANGED -> Unit
                RecoverySignal.Outcome.TIMED_OUT -> Unit
                RecoverySignal.Outcome.INTERRUPTED -> return false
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
