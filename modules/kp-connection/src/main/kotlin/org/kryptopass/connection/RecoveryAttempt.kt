package org.kryptopass.connection

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import org.kryptopass.devices.DeviceConnectionState
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.DeviceRecoveryInfo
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
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.transport.LanPeerEndpoint
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.RecoveryRoutePolicy
import org.kryptopass.transport.RecoverySignal
import org.kryptopass.transport.WebRtcTransport

// One bounded episode of attempts to reach one trusted device.

internal fun Controller.runDurableReconnect(attempt: DurableRecoveryAttempt) {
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
            var identity: DeviceIdentity? = null
            var transport: WebRtcTransport? = null
            var sessionId: ByteArray? = null
            var pendingEstablished: EstablishedSession? = null
            var transferredThisAttempt = false
            var failure: String? = null
            var proving = false
            val attemptStartedAt = System.nanoTime()
            val cancellation = PairingCancellation()
            attempt.noiseCancellation.set(cancellation)
            try {
                if (!isValidRecoveryEndpoint(endpoint)) {
                    fatalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                    break
                }
                identity = (identities.read() as? OwnIdentity.Ready)?.identity
                    ?: throw PairingException(PairingErrorCode.TRUST_FAILURE)
                val trust = trustRepository(identity)
                val expectedPeer = trust.lookupTrustedPeer(idBytes)
                    ?: throw PairingException(PairingErrorCode.TRUST_FAILURE)
                expectedPeer.validate()
                if (expectedPeer.deviceId().let { actual ->
                        try { MessageDigest.isEqual(actual, idBytes) } finally { actual.fill(0) }
                    }.not()
                ) {
                    throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
                }
                if (!trustMatchesExact(identity, trust, expectedPeer)) {
                    throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
                }
                if (attempt.isCancelled()) throw PairingException(PairingErrorCode.CANCELLED)

                ensureEndpointPolicy(endpoint)
                val localDeviceId = identity.publicIdentity().deviceId()
                try {
                    transport = if (endpoint.isInternetMode) {
                        val roomId = decodeLowerHex(checkNotNull(endpoint.roomHex), INTERNET_ROOM_BYTES)
                            ?: throw PairingException(PairingErrorCode.PROTOCOL)
                        try {
                            WebRtcTransport.forInternetReconnect(
                                appContext,
                                checkNotNull(endpoint.relayOrigin),
                                roomId,
                                localDeviceId,
                            )
                        } finally {
                            roomId.fill(0)
                        }
                    } else {
                        WebRtcTransport.forDurableReconnect(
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
                    throw PairingException(PairingErrorCode.CANCELLED)
                }
                val clientTimeout = minOf(
                    SESSION_TIMEOUT_MS,
                    TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L),
                )
                proving = true
                pendingEstablished = PairingClient(identity).reconnect(
                    expectedPeer = expectedPeer,
                    sessionId = sessionId,
                    transport = transport,
                    trust = trust,
                    cancellation = cancellation,
                    timeoutMillis = clientTimeout,
                )
                proving = false
                ensurePersistedTrustMatches(trust, pendingEstablished.peer)
                if (attempt.isCancelled() || operationIsBusyForDurable()) {
                    throw PairingException(PairingErrorCode.CANCELLED)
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
                    throw PairingException(PairingErrorCode.CANCELLED)
                }
                transferred = true
                transferredThisAttempt = true
                pendingEstablished = null
                return
            } catch (error: PairingTransportException) {
                failure = "transport_${error.error.name}"
                when (error.error) {
                    PairingTransportError.CANCELLED -> {
                        finalReason = DeviceDisconnectReason.CANCELLED
                        if (attempt.isCancelled() || closed.get() || operationIsBusyForDurable()) break
                    }
                    else -> finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                }
            } catch (error: PairingException) {
                failure = "pairing_${error.code.name}"
                if (proving && error.code.notProven) {
                    finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                    doubt(idHex, endpoint)
                    // The room is only this device's, so it is tried again there; an address of the network is not.
                    if (endpoint.isInternetMode) continue else break
                }
                when (error.code) {
                    PairingErrorCode.IDENTITY_MISMATCH,
                    PairingErrorCode.TRUST_FAILURE -> {
                        fatalReason = DeviceDisconnectReason.TRUST_REVOKED
                        finalReason = DeviceDisconnectReason.TRUST_REVOKED
                    }
                    PairingErrorCode.PROTOCOL,
                    PairingErrorCode.CRYPTO,
                    PairingErrorCode.REMOTE_ABORTED -> {
                        fatalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                        finalReason = DeviceDisconnectReason.PROTOCOL_ERROR
                    }
                    PairingErrorCode.CANCELLED,
                    PairingErrorCode.CLOSED -> finalReason = DeviceDisconnectReason.CANCELLED
                    else -> finalReason = DeviceDisconnectReason.TRANSPORT_ERROR
                }
                if (fatalReason != null || finalReason == DeviceDisconnectReason.CANCELLED) break
            } catch (_: TrustStoreException) {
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
                        " port=${endpoint?.port ?: 0}" +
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
        if (fatalReason != null) postStatus(PairingStatus.TRUST_ERROR)
        else if (attempt.manual && !transferred && !attempt.isCancelled() &&
            !closed.get() && !operationIsBusyForDurable()
        ) {
            postStatus(PairingStatus.CONNECTION_ERROR)
        }
        if (!transferred && !closed.get() && !operationIsBusyForDurable()) maybeStartAnotherAutoResume()
        idBytes.fill(0)
    }
}

/** How a handshake fails with whoever is not the device, or no longer wants this phone: whoever answers can cause it. */
internal val PairingErrorCode.notProven: Boolean
    get() = this == PairingErrorCode.IDENTITY_MISMATCH || this == PairingErrorCode.PROTOCOL ||
        this == PairingErrorCode.CRYPTO || this == PairingErrorCode.REMOTE_ABORTED

internal fun Controller.doubt(idHex: String, endpoint: RecoveryEndpoint) {
    if (endpoint.isInternetMode) return
    endpointDoubts.note(idHex, endpoint.host, endpoint.port)
    android.util.Log.w("KryptoPassRecovery", "phase=not_proven route=lan peer=${idHex.take(8)} port=${endpoint.port}")
}

internal fun Controller.durableTrustStillValid(deviceId: ByteArray): Boolean {
    var identity: DeviceIdentity? = null
    return try {
        identity = (identities.read() as? OwnIdentity.Ready)?.identity ?: return false
        val localId = checkNotNull(identity).publicIdentity().deviceId()
        try {
            val trust = trustStore.of(localId)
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

internal fun Controller.publishDurableRetryState(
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

internal fun Controller.operationIsBusyForDurable(): Boolean = synchronized(operationLock) { operation != null }

internal fun jitteredBackoffMillis(attempt: Int, random: SecureRandom): Long {
    val base = RECOVERY_BACKOFF_MILLIS[attempt - 1]
    val range = (base / 5L).toInt()
    val jitter = if (range == 0) 0 else random.nextInt(range * 2 + 1) - range
    return (base + jitter).coerceAtLeast(1L)
}

internal class DurableRecoveryAttempt(
    private val owner: Controller,
    val deviceId: DeviceId,
    endpoint: RecoveryEndpoint,
    val manual: Boolean,
    val generation: Long,
) {
    val endpoint = AtomicReference(endpoint)
    val transport = AtomicReference<WebRtcTransport?>(null)
    val noiseCancellation = AtomicReference<PairingCancellation?>(null)
    val signalRevisionAtStart = owner.recoverySignal.snapshot().revision
    private val cancelled = AtomicBoolean(false)

    /** False while it waits for its next try. */
    val dialling: Boolean get() = noiseCancellation.get() != null

    @Volatile
    var thread: Thread? = null

    fun isCancelled(): Boolean = cancelled.get()

    fun updateEndpoint(value: LanPeerEndpoint) {
        if (value.mode != DURABLE_MODE || value.deviceIdHint != deviceIdHex(deviceId) ||
            !LanAddress.isAllowed(value.host) || value.port !in 1..65535
        ) {
            return
        }
        val lanEndpoint = RecoveryEndpoint(value.host, value.port)
        while (true) {
            val current = endpoint.get()
            val state = owner.networkWatch.now()
            if (!RecoveryRoutePolicy.preferLan(current.isInternetMode, true,
                    state.lanAllowed)) return
            if (current == lanEndpoint) return
            if (endpoint.compareAndSet(current, lanEndpoint)) {
                owner.recoverySignal.signal()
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
            if (cancelled.get() || owner.closed.get() || owner.operationIsBusyForDurable()) {
                return DurableWaitResult.CANCELLED
            }
            var now = System.nanoTime()
            if (recoveryDeadlineNanos - now <= 0L) return DurableWaitResult.WINDOW_EXPIRED
            if (now - nextTrustCheck >= 0L) {
                val idBytes = deviceId.copyBytes()
                val trusted = try { owner.durableTrustStillValid(idBytes) } finally { idBytes.fill(0) }
                if (!trusted) return DurableWaitResult.TRUST_REVOKED
                nextTrustCheck = now + TRUST_CHECK_INTERVAL_NANOS
            }

            val snapshot = owner.recoverySignal.snapshot()
            val action = RecoverySignal.decide(
                snapshot = snapshot,
                requiresInternet = requiresInternet,
                mayContinue = !cancelled.get() && !owner.closed.get() && !owner.operationIsBusyForDurable(),
            )
            if (action == RecoverySignal.Action.STOP) return DurableWaitResult.CANCELLED
            if (snapshot.revision != currentRevision) {
                currentRevision = snapshot.revision
                if (action == RecoverySignal.Action.ATTEMPT) {
                    offlineSince?.let { owner.recoveryLog("durable_backoff", "internet_restored", now - it) }
                    return DurableWaitResult.READY
                }
            }
            if (action == RecoverySignal.Action.WAIT_FOR_INTERNET && offlineSince == null) {
                offlineSince = now
                owner.recoveryLog("durable_backoff", "internet_unavailable")
            }
            val retryRemaining = retryAtNanos - now
            val recoveryRemaining = recoveryDeadlineNanos - now
            if (action == RecoverySignal.Action.ATTEMPT && retryRemaining <= 0L) {
                return DurableWaitResult.READY
            }
            now = System.nanoTime()
            val waitRemaining = when (action) {
                RecoverySignal.Action.WAIT_FOR_INTERNET -> recoveryRemaining
                RecoverySignal.Action.ATTEMPT -> minOf(retryRemaining.coerceAtLeast(1L), recoveryRemaining)
                RecoverySignal.Action.STOP -> return DurableWaitResult.CANCELLED
            }
            val trustRemaining = (nextTrustCheck - now).coerceAtLeast(1L)
            when (owner.recoverySignal.awaitChange(currentRevision, minOf(waitRemaining, trustRemaining)).outcome) {
                RecoverySignal.Outcome.CHANGED,
                RecoverySignal.Outcome.TIMED_OUT -> Unit
                RecoverySignal.Outcome.INTERRUPTED -> return DurableWaitResult.CANCELLED
            }
        }
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        noiseCancellation.get()?.cancel()
        transport.get()?.cancel()
        owner.recoverySignal.signal()
        thread?.interrupt()
    }
}
