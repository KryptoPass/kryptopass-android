package org.kryptopass.connection

import java.util.concurrent.CompletableFuture
import org.kryptopass.devices.DeviceId
import org.kryptopass.net.LanAddress
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.LocalApproval
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.PairingClient
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.peers.PairingListener
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.transport.ConnectableTransport
import org.kryptopass.transport.LanEndpointRace
import org.kryptopass.transport.RecoveryEndpoint
import org.kryptopass.transport.TcpFrameTransport
import org.kryptopass.transport.WebRtcTransport

// Answering a code that another device shows.

/** Parses, connects, and runs one pairing or reconnect session on a worker thread. Null if something else is running. */
internal fun Controller.connect(code: String, onEnd: (PairingStatus, DeviceId?) -> Unit): Attempt? {
    val op = beginBusyOperation(onEnd = onEnd) ?: return null
    cancelActiveDurableAttempt()
    postOperationStatus(op, PairingStatus.CONNECTING)
    worker.execute {
        var bootstrap: PairingBootstrap? = null
        var transport: ConnectableTransport? = null
        var identity: DeviceIdentity? = null
        var pendingEstablishedSession: EstablishedSession? = null
        var sessionTransferred = false
        try {
            awaitDurableRecoveryDrain(op)
            requireActive(op)
            when (val parsed = PairingBootstrapParser.parse(code)) {
                is BootstrapParseResult.Failure -> {
                    finishOperation(op, when (parsed.reason) {
                        BootstrapFailure.EXPIRED -> PairingStatus.EXPIRED
                        BootstrapFailure.MALFORMED -> PairingStatus.INVALID_CODE
                    })
                    return@execute
                }
                is BootstrapParseResult.Success -> bootstrap = parsed.value
            }
            val parsedBootstrap = checkNotNull(bootstrap)
            // An auto code is a LAN code that also names a relay room to fall back to.
            val autoFallback = parsedBootstrap.carrier == PairingCarrier.LAN_WEBRTC &&
                parsedBootstrap.relayOrigin != null && parsedBootstrap.copyRoomId()?.also { it.fill(0) } != null
            var internetCarrier = parsedBootstrap.carrier == PairingCarrier.INTERNET_WEBRTC
            var host = if (internetCarrier) "" else parsedBootstrap.host
            var lanPort = parsedBootstrap.port
            if (parsedBootstrap.carrier == PairingCarrier.LAN_WEBRTC && !LanAddress.isAllowed(host)) {
                finishOperation(op, PairingStatus.FAILED)
                return@execute
            }
            profileReady = false
            // Only linking makes an identity: reconnecting never does.
            val own = if (parsedBootstrap is PairingBootstrap.Pairing) identities.readOrCreate() else identities.read()
            identity = when (own) {
                is OwnIdentity.Ready -> own.identity
                else -> {
                    finishOperation(op, when (own) {
                        OwnIdentity.None -> PairingStatus.NEEDS_PAIRING
                        OwnIdentity.Unavailable -> PairingStatus.FAILED
                        else -> PairingStatus.PROFILE_ERROR
                    })
                    return@execute
                }
            }
            // It makes the list if it is missing: a new identity has none, and without one it trusts nobody.
            val trust = trustRepository(checkNotNull(identity))
            refreshDeviceDirectory(trust)
            finishForgetting()
            profileReady = true
            // Cancellation may arrive while the first profile is created; do not start I/O after it.
            requireActive(op)
            if (parsedBootstrap is PairingBootstrap.Reconnect) {
                val expectedId = parsedBootstrap.copyExpectedDeviceId()
                val known = try { trust.lookupTrustedPeer(expectedId) != null } finally { expectedId.fill(0) }
                if (!known) {
                    finishOperation(op, PairingStatus.NEEDS_PAIRING)
                    return@execute
                }
            }
            val cancellation = op.cancellation
            requireActive(op)
            val refusal = if (parsedBootstrap.carrier == PairingCarrier.LAN_WEBRTC) lanRefusal() else null
            if (refusal.barsLan()) {
                // The privacy policy or Android forbids LAN; an auto code still has the relay.
                android.util.Log.i("KryptoPassPairing", "Pairing without LAN reason=$refusal relay=$autoFallback")
                if (!autoFallback) throw PairingTransportException(PairingTransportError.CANCELLED)
                internetCarrier = true
            }
            // An offer with several addresses: race them and keep the first that answers.
            if (!internetCarrier && parsedBootstrap.lanEndpoints.size > 1) {
                val winner = LanEndpointRace.first(
                    parsedBootstrap.lanEndpoints,
                    LAN_RACE_TIMEOUT_MS,
                    ::lanSocketFactory,
                ) { closed.get() || op.finished.get() || cancellation.isCancelled }
                requireActive(op)
                when {
                    winner != null -> {
                        host = winner.host
                        lanPort = winner.port
                    }
                    autoFallback -> {
                        android.util.Log.i("KryptoPassPairing", "Auto pairing: no offered LAN address answered, trying the relay")
                        internetCarrier = true
                    }
                    else -> throw PairingTransportException(PairingTransportError.TIMEOUT)
                }
            }
            // The advertised address may not be reachable from this network at all. An auto code
            // then goes straight to its relay instead of giving up.
            if (autoFallback && !internetCarrier && lanPass(host) == null) {
                android.util.Log.i("KryptoPassPairing", "Auto pairing: no LAN route to the advertised address, trying the relay")
                internetCarrier = true
            }
            fun openInternetTransport(): WebRtcTransport {
                val transportSession = parsedBootstrap.copySessionId()
                val roomId = parsedBootstrap.copyRoomId()
                    ?: throw PairingException(PairingErrorCode.PROTOCOL)
                val localId = checkNotNull(identity).publicIdentity().deviceId()
                try {
                    return WebRtcTransport.forInternetPairing(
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
                PairingCarrier.LOOPBACK_TCP -> TcpFrameTransport(parsedBootstrap.port)
                PairingCarrier.LAN_WEBRTC -> {
                    val transportSession = parsedBootstrap.copySessionId()
                    try {
                        WebRtcTransport(appContext, host, lanPort, transportSession)
                    } finally {
                        transportSession.fill(0)
                    }
                }
                PairingCarrier.INTERNET_WEBRTC -> openInternetTransport()
            }
            if (!internetCarrier && parsedBootstrap.carrier == PairingCarrier.LAN_WEBRTC) {
                prepareLanPolicy(transport as WebRtcTransport, host)
            }
            synchronized(operationLock) {
                requireActive(op)
                op.transport = transport
            }
            requireActive(op)
            if (internetCarrier) {
                val internetTransport = transport as? WebRtcTransport
                    ?: throw PairingException(PairingErrorCode.PROTOCOL)
                prepareInternetIce(internetTransport, checkNotNull(identity)) {
                    closed.get() || op.finished.get() || cancellation.isCancelled
                }
            }
            requireActive(op)
            if (autoFallback && !internetCarrier) {
                try {
                    (transport as WebRtcTransport).connect(AUTO_LAN_TIMEOUT_MS)
                } catch (error: PairingTransportException) {
                    if (error.error == PairingTransportError.CANCELLED) throw error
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
            val client = PairingClient(identity)
            val listener = PairingListener { state ->
                onState(op, state)
            }
            val sessionId = parsedBootstrap.copySessionId()
            try {
                val session = when (parsedBootstrap) {
                    is PairingBootstrap.Pairing -> {
                        client.pair(
                            invitation = parsedBootstrap.invitation,
                            sessionId = sessionId,
                            transport = transport,
                            trust = trust,
                            approval = sasApproval(op),
                            cancellation = cancellation,
                            timeoutMillis = SESSION_TIMEOUT_MS,
                            listener = listener,
                        )
                    }
                    is PairingBootstrap.Reconnect -> {
                        val expectedId = parsedBootstrap.copyExpectedDeviceId()
                        try {
                            val expected = trust.lookupTrustedPeer(expectedId)
                                ?: throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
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
                        ?: throw PairingException(PairingErrorCode.PROTOCOL)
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
                        host.takeIf { parsedBootstrap.carrier == PairingCarrier.LAN_WEBRTC && !internetCarrier },
                        authenticatedEndpoint = authenticatedEndpoint,
                        byPerson = true,
                    )
                ) {
                    session.close()
                    pendingEstablishedSession = null
                    finishOperation(op, PairingStatus.CANCELLED)
                    return@execute
                }
                sessionTransferred = true
                pendingEstablishedSession = null // the session actor now owns it
                finishOperation(op, if (parsedBootstrap is PairingBootstrap.Reconnect) PairingStatus.RECONNECTED else PairingStatus.TRUSTED)
            } finally {
                sessionId.fill(0)
            }
        } catch (_: TurnUnavailableException) {
            logAttemptFailure("turn_unavailable", null)
            finishOperation(op, PairingStatus.TURN_UNAVAILABLE)
        } catch (error: PairingTransportException) {
            logAttemptFailure("transport_${error.error}", error)
            finishOperation(op, when (error.error) {
                PairingTransportError.CANCELLED -> PairingStatus.CANCELLED
                PairingTransportError.TIMEOUT -> PairingStatus.TIMED_OUT
                else -> PairingStatus.CONNECTION_ERROR
            })
        } catch (error: PairingException) {
            logAttemptFailure("pairing_${error.code}", error)
            finishOperation(op, statusFor(error.code))
        } catch (error: TrustStoreException) {
            logAttemptFailure("trust_store", error)
            profileReady = false
            finishOperation(op, PairingStatus.TRUST_ERROR)
        } catch (error: Exception) {
            logAttemptFailure(error.javaClass.simpleName, error)
            finishOperation(op, PairingStatus.FAILED)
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
    return Attempt { cancelAttempt(op) }
}

/** What is wrong with a code, without connecting. Null if it can be tried. */
internal fun codeProblem(code: String): PairingStatus? = when (val parsed = PairingBootstrapParser.parse(code)) {
    is BootstrapParseResult.Success -> { parsed.value.close(); null }
    is BootstrapParseResult.Failure -> when (parsed.reason) {
        BootstrapFailure.EXPIRED -> PairingStatus.EXPIRED
        BootstrapFailure.MALFORMED -> PairingStatus.INVALID_CODE
    }
}

/** Why an attempt ended and where: class and line only, never its values. */
internal fun logAttemptFailure(reason: String, error: Throwable?) {
    val at = error?.stackTrace?.firstOrNull { it.className.startsWith("org.kryptopass") }
    android.util.Log.i("KryptoPassPairing", "Attempt failed reason=$reason at=${at?.fileName}:${at?.lineNumber}")
}

/** The human comparison of the SAS, shared by whichever side of a pairing this device is. */
internal fun Controller.sasApproval(op: Operation) = LocalApproval {
    val future = CompletableFuture<LocalDecision>()
    synchronized(operationLock) {
        requireActive(op)
        op.pendingApproval = future
        val response = askPerson(it).toCompletableFuture()
        op.uiApproval = response
        response.whenComplete { decision, error ->
            if (error != null) future.complete(LocalDecision.REJECT)
            else future.complete(decision ?: LocalDecision.REJECT)
        }
    }
    future
}
