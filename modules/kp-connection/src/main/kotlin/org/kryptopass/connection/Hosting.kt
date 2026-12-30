package org.kryptopass.connection

import android.os.Handler
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import org.kryptopass.net.LanEnd
import org.kryptopass.net.PassAnswer
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.HostNegotiation
import org.kryptopass.peers.HostedInvitation
import org.kryptopass.peers.LanSignalingServer
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.PairingBootstrapText
import org.kryptopass.peers.PairingClient
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.peers.PairingListener
import org.kryptopass.peers.PairingState
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.transport.WebRtcTransport
import org.kryptopass.transport.androidNetwork

/** What [DeviceHosting] asks before letting a trusted device in. */
internal fun Controller.hostingGuests() = object : DeviceHosting.Guests {
    override fun acceptsResume(deviceId: ByteArray): Boolean {
        val idHex = deviceId.toLowerHex()
        val blocked = synchronized(operationLock) {
            // Both sides may try at once; refusing here lets the jittered retry settle it. Between two tries of ours, the
            // one that arrives wins: two phones that refused each other also while waiting would never meet.
            val trying = durableAttempt?.let { it.dialling || deviceIdHex(it.deviceId) != idHex } == true
            operation != null || trying || idHex in blockedDurablePeerIds ||
                activeSession?.let { deviceIdHex(it.deviceId) != idHex } == true
        }
        return !blocked && !recoveryMetadata.stoppedHere(idHex) && durableTrustStillValid(deviceId)
    }

    override fun localDeviceIdHex(): String? = (identities.read() as? OwnIdentity.Ready)?.identity?.use { identity ->
        val id = identity.publicIdentity().deviceId()
        try {
            id.toLowerHex()
        } finally {
            id.fill(0)
        }
    }

    override fun resume(
        negotiation: HostNegotiation,
        deviceId: ByteArray,
        relayOrigin: String?,
    ): CompletableFuture<Unit> = acceptResume(negotiation, deviceId, relayOrigin)
}

// Being the one that waits: for a new device with a code of ours, or for a trusted one that comes back.

/** Listens for known peers while the app is open, or always if the user turned that on. */
internal fun Controller.setHostingForeground(foreground: Boolean) {
    hostingForeground = foreground
    hosting.setActive(!closed.get() && (hostingForeground || hostingKeepAlive))
}

internal fun Controller.setHostingKeepAlive(keepAlive: Boolean) {
    hostingKeepAlive = keepAlive
    hosting.setActive(!closed.get() && (hostingForeground || hostingKeepAlive))
}

/**
 * The room this phone holds for [peerIdHex] on the signaling server, created on first use
 * so the peer can dial this phone from outside the LAN. Routing only; never authorization.
 */
internal fun Controller.hostedRoomFor(peerIdHex: String): HostedRoom? {
    val origin = relayOrigin() ?: return null
    // A room in another server is of no use once the person changes it.
    hosting.roomFor(peerIdHex)?.takeIf { it.relayOrigin == origin }?.let { return it }
    val room = ByteArray(32).also(SecureRandom()::nextBytes)
    val created = try {
        HostedRoom(peerIdHex, origin, room.toLowerHex())
    } finally {
        room.fill(0)
    }
    val added = hosting.addRoom(created)
    android.util.Log.i("KryptoPassRecovery", "phase=hosted_room peer=${peerIdHex.take(8)} created=$added")
    return created.takeIf { added }
}

internal fun Controller.acceptResume(
    negotiation: HostNegotiation,
    deviceId: ByteArray,
    relayOrigin: String?,
): CompletableFuture<Unit> {
    val done = CompletableFuture<Unit>()
    val op = beginBusyOperation()
    if (op == null) {
        runCatching { negotiation.close() }
        done.complete(Unit)
        return done
    }
    cancelActiveDurableAttempt()
    postOperationStatus(op, PairingStatus.CONNECTING)
    worker.execute {
        var identity: DeviceIdentity? = null
        var transport: WebRtcTransport? = null
        var established: EstablishedSession? = null
        val sessionId = ByteArray(16).also(SecureRandom()::nextBytes)
        try {
            awaitDurableRecoveryDrain(op)
            identity = (identities.read() as? OwnIdentity.Ready)?.identity
                ?: throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            val trust = trustRepository(checkNotNull(identity))
            val expected = trust.lookupTrustedPeer(deviceId)
                ?: throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            negotiation.announceSession(sessionId)
            transport = openHostTransport(op, negotiation, relayOrigin, checkNotNull(identity))
            transport.connect(SESSION_TIMEOUT_MS)
            requireActive(op)
            val session = PairingClient(checkNotNull(identity)).hostReconnect(
                expectedPeer = expected,
                sessionId = sessionId,
                transport = transport,
                trust = trust,
                cancellation = op.cancellation,
                timeoutMillis = SESSION_TIMEOUT_MS,
                listener = hostStateListener(op),
            )
            established = session
            ensurePersistedTrustMatches(trust, session.peer)
            if (installSession(op, session, trust, recoveryHost = null)) {
                established = null
                transport = null
                finishOperation(op, PairingStatus.RECONNECTED)
            } else {
                finishOperation(op, PairingStatus.CANCELLED)
            }
        } catch (failure: Exception) {
            android.util.Log.w("KryptoPassPairing", "Hosted resume failed reason=${failure.javaClass.simpleName}")
            finishOperation(op, hostFailureStatus(failure))
        } finally {
            sessionId.fill(0)
            identity?.close()
            established?.close()
            transport?.close()
            op.transport = null
            runCatching { negotiation.close() }
            clearOperation(op)
            done.complete(Unit)
        }
    }
    return done
}

/**
 * Issues one invitation and waits for the device that answers it. Every state, including a
 * single terminal one, reaches [onState] on the main thread. The handle cancels this
 * invitation only, never another session. When the invitation ends without pairing, the
 * global status returns to the profile's real state: an invitation failure is reported to
 * its caller, not left behind as a broken device list. Trust still takes the SAS.
 * @return null, without a word to [onState], while something else is going on.
 */
internal fun Controller.inviteDevice(onState: (InvitationState) -> Unit): Attempt? {
    val op = beginBusyOperation()
    if (op == null) {
        android.util.Log.w("KryptoPassPairing", "Invitation refused reason=busy")
        return null
    }
    val reporter = InvitationReporter(mainHandler, onState)
    reporter.emit(InvitationState.Preparing)
    cancelActiveDurableAttempt()
    postOperationStatus(op, PairingStatus.CONNECTING)
    worker.execute {
        var outcome: InvitationState = InvitationState.Failed(InvitationFailure.CONNECTION)
        var stage = "drain"
        var identity: DeviceIdentity? = null
        var transport: WebRtcTransport? = null
        var established: EstablishedSession? = null
        var negotiation: HostNegotiation? = null
        val random = SecureRandom()
        val sessionId = ByteArray(16).also(random::nextBytes)
        val room = ByteArray(32).also(random::nextBytes)
        val hosted = HostedInvitation.issue(INVITATION_LIFETIME_MILLIS)
        val waiting = ArrayList<AutoCloseable>()
        // The sheet says when the relay route died while the code is still on screen.
        val shown = java.util.concurrent.atomic.AtomicReference<InvitationState.Ready?>()
        val relayLost = java.util.concurrent.atomic.AtomicBoolean(false)
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            awaitDurableRecoveryDrain(op)
            requireActive(op)
            stage = "identity"
            identity = loadOrCreateIdentity()
            val trust = trustRepository(checkNotNull(identity))
            refreshDeviceDirectory(trust)
            finishForgetting()
            stage = "listen"
            val guest = CompletableFuture<Pair<HostNegotiation, String?>>()
            val offerGuest = { candidate: HostNegotiation, origin: String? ->
                if (!guest.complete(candidate to origin)) runCatching { candidate.close() }
            }
            val lan = listenForInvitedGuest(sessionId, waiting, offerGuest)
            // Asked only now: waiting for what was going on can take long, and the person may have changed it.
            val relay = relayOrigin()?.let { server -> (passes.internet() as? PassAnswer.Given)?.let { server to it.pass } }?.let { (server, pass) ->
                val hostedRoom = HostedRoom("", server, room.toLowerHex())
                // Whoever already came in by this server can finish; with nobody yet, the code stops waiting there.
                val socket = RelayHostSocket(DeviceHosting.relayClient(pass.androidNetwork()), DeviceHosting.hostUrl(hostedRoom)) {
                    answered.get() || relayOrigin() == server
                }
                val candidate = HostNegotiation(socket)
                // The negotiation owns the socket; the winner is removed from this list by identity.
                waiting += candidate
                Thread({
                    runCatching {
                        candidate.awaitRelayGuest(INVITATION_LIFETIME_MILLIS) { true }
                        // The socket only asks while nothing arrives: who came right after the change gets no answer.
                        if (relayOrigin() != server) throw java.io.IOException("server_changed")
                        candidate.announceSession(sessionId)
                        offerGuest(candidate, server)
                    }.onFailure {
                        // Nobody waits in that room any more, although the code stays on screen.
                        runCatching { candidate.close() }
                        android.util.Log.i("KryptoPassPairing", "Invitation relay wait ended reason=${it.javaClass.simpleName}: ${it.message?.take(80)}")
                        relayLost.set(true)
                        if (!answered.get()) shown.get()?.let { ready -> reporter.emit(ready.copy(relayLost = true)) }
                    }
                }, "kp-invite-relay").apply { isDaemon = true }.start()
                server
            }
            android.util.Log.i("KryptoPassPairing", "Invitation routes lan=${lan != null} relay=${relay != null}")
            if (lan == null && relay == null) {
                outcome = InvitationState.Failed(InvitationFailure.NO_NETWORK)
                throw PairingTransportException(PairingTransportError.IO)
            }
            stage = "encode"
            val qr = hosted.invitation.toQrBytes()
            val code = try {
                PairingBootstrapText.encode(
                    sessionId, qr, lan?.first, lan?.second ?: 0, relay, room.takeIf { relay != null },
                )
            } finally {
                qr.fill(0)
            }
            requireActive(op)
            val ready = InvitationState.Ready(code, System.currentTimeMillis() + INVITATION_LIFETIME_MILLIS, relayLost.get())
            shown.set(ready)
            reporter.emit(ready)
            if (relayLost.get() && !ready.relayLost) reporter.emit(ready.copy(relayLost = true))
            stage = "await-guest"
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(INVITATION_LIFETIME_MILLIS)
            var arrived: Pair<HostNegotiation, String?>? = null
            while (arrived == null) {
                requireActive(op)
                if (System.nanoTime() >= deadline) throw PairingException(PairingErrorCode.EXPIRED)
                // Without a listener in the local network nobody could answer this code any more.
                if (lan == null && relayLost.get() && !guest.isDone) throw PairingTransportException(PairingTransportError.IO)
                arrived = runCatching { guest.get(200, TimeUnit.MILLISECONDS) }.getOrNull()
            }
            answered.set(true)
            negotiation = arrived.first
            waiting.remove(negotiation)
            // The code is spent: stop the other route's listener right away.
            waiting.forEach { runCatching { it.close() } }
            waiting.clear()
            android.util.Log.i("KryptoPassPairing", "Invitation answered route=${if (arrived.second == null) "lan" else "relay"}")
            reporter.emit(InvitationState.Connecting)
            stage = "transport"
            transport = openHostTransport(op, arrived.first, arrived.second, checkNotNull(identity))
            transport.connect(SESSION_TIMEOUT_MS)
            requireActive(op)
            stage = "pairing"
            val session = PairingClient(checkNotNull(identity)).hostPairing(
                hosted = hosted,
                sessionId = sessionId,
                transport = transport,
                trust = trust,
                approval = sasApproval(op),
                cancellation = op.cancellation,
                timeoutMillis = SESSION_TIMEOUT_MS,
                listener = PairingListener { state ->
                    onState(op, state)
                    if (state == PairingState.AWAITING_LOCAL_APPROVAL) reporter.emit(InvitationState.Verifying)
                },
            )
            established = session
            stage = "install"
            ensurePersistedTrustMatches(trust, session.peer)
            if (installSession(op, session, trust, recoveryHost = null, byPerson = true)) {
                established = null
                transport = null
                arrived.second?.takeIf { it == relayOrigin() }?.let { origin ->
                    val peer = session.peer.deviceId()
                    try {
                        hosting.addRoom(HostedRoom(peer.toLowerHex(), origin, room.toLowerHex()))
                    } finally {
                        peer.fill(0)
                    }
                }
                outcome = InvitationState.Paired(checkNotNull(op.peer))
            } else {
                outcome = InvitationState.Cancelled
            }
        } catch (failure: Exception) {
            val previous = outcome
            outcome = when {
                op.cancellation.isCancelled || op.finished.get() || closed.get() -> InvitationState.Cancelled
                previous is InvitationState.Failed && previous.reason == InvitationFailure.NO_NETWORK -> previous
                else -> invitationOutcome(failure)
            }
            android.util.Log.w(
                "KryptoPassPairing",
                "Invitation failed stage=$stage reason=${failure.javaClass.simpleName}: ${failure.message?.take(80)} " +
                    "code=${(failure as? PairingException)?.code} outcome=$outcome " +
                    "at=${failure.stackTrace.firstOrNull { it.className.startsWith("org.kryptopass") }?.let { "${it.fileName}:${it.lineNumber}" }}",
            )
        } finally {
            op.pendingApproval?.complete(LocalDecision.CANCEL)
            op.uiApproval?.complete(LocalDecision.CANCEL)
            sessionId.fill(0)
            room.fill(0)
            hosted.close()
            identity?.close()
            established?.close()
            transport?.close()
            op.transport = null
            waiting.forEach { runCatching { it.close() } }
            negotiation?.let { runCatching { it.close() } }
            val settled = if (outcome is InvitationState.Paired) PairingStatus.TRUSTED else settledProfileStatus()
            synchronized(operationLock) {
                op.finished.set(true)
                op.terminalStatus = settled
            }
            clearOperation(op)
            android.util.Log.i("KryptoPassPairing", "Invitation finished stage=$stage outcome=$outcome status=${settled.name}")
            reporter.emit(outcome)
        }
    }
    return Attempt { cancelAttempt(op) }
}

/** Cancels [op] only if it is still the running attempt; a late cancel is a no-op. */
internal fun Controller.cancelAttempt(op: Operation) {
    val owned = synchronized(operationLock) {
        if (operation !== op || op.finished.get()) return@synchronized false
        op.finished.set(true)
        op.terminalStatus = PairingStatus.CANCELLED
        postStatus(PairingStatus.CLOSING)
        true
    }
    android.util.Log.i("KryptoPassPairing", "Linking cancel requested active=$owned")
    if (!owned) return
    op.cancellation.cancel()
    op.pendingApproval?.complete(LocalDecision.CANCEL)
    op.uiApproval?.complete(LocalDecision.CANCEL)
    op.transport?.cancel()
}

internal fun Controller.invitationOutcome(failure: Exception): InvitationState = when (hostFailureStatus(failure)) {
    PairingStatus.CANCELLED -> InvitationState.Cancelled
    PairingStatus.EXPIRED -> InvitationState.Expired
    PairingStatus.REJECTED -> InvitationState.Failed(InvitationFailure.REJECTED)
    PairingStatus.TRUST_ERROR -> InvitationState.Failed(InvitationFailure.TRUST)
    PairingStatus.PROFILE_ERROR -> InvitationState.Failed(InvitationFailure.PROFILE)
    else -> InvitationState.Failed(InvitationFailure.CONNECTION)
}

/** Delivers invitation states on the main thread; nothing passes the first terminal state. */
private class InvitationReporter(private val mainHandler: Handler, private val sink: (InvitationState) -> Unit) {
    private val finished = AtomicBoolean(false)
    private var delivered = false // main thread only

    fun emit(state: InvitationState) {
        if (finished.get() || (state.terminal && !finished.compareAndSet(false, true))) return
        android.util.Log.i("KryptoPassPairing", "Invitation state=$state")
        mainHandler.post {
            if (delivered) return@post
            if (state.terminal) delivered = true
            sink(state)
        }
    }
}

/** Binds a LAN listener for this one invitation; returns the address to publish, if any. */
internal fun Controller.listenForInvitedGuest(
    sessionId: ByteArray,
    waiting: MutableList<AutoCloseable>,
    offerGuest: (HostNegotiation, String?) -> Unit,
): Pair<String, Int>? {
    val pass = lanPass(null) ?: return null
    val address = (pass.end as? LanEnd.ListenAt)?.at ?: return null
    val server = LanSignalingServer(address)
    waiting += server
    val path = HostNegotiation.pairingPath(sessionId)
    Thread({
        runCatching {
            server.accept(INVITATION_LIFETIME_MILLIS) { it == path && passes.holds(pass) }?.let { connection ->
                offerGuest(HostNegotiation(connection), null)
            }
        }
    }, "kp-invite-lan").apply { isDaemon = true }.start()
    return checkNotNull(address.hostAddress) to server.port
}

internal fun Controller.openHostTransport(
    op: Operation,
    negotiation: HostNegotiation,
    relayOrigin: String?,
    identity: DeviceIdentity,
): WebRtcTransport {
    val transport = if (relayOrigin != null) {
        WebRtcTransport.forRelayHost(appContext, relayOrigin, negotiation)
    } else {
        WebRtcTransport.forLanHost(appContext, negotiation)
    }
    synchronized(operationLock) {
        requireActive(op)
        op.transport = transport
    }
    if (relayOrigin != null) {
        prepareInternetIce(transport, identity) { closed.get() || op.finished.get() || op.cancellation.isCancelled }
    } else {
        val pass = lanPass(null) ?: throw PairingTransportException(PairingTransportError.CANCELLED)
        transport.configureLanNetworkPolicy(pass, passes::holds)
    }
    return transport
}

/** @throws TrustStoreException if there is one that cannot be used. @throws IOException if the phone does not answer. */
internal fun Controller.loadOrCreateIdentity(): DeviceIdentity = when (val own = identities.readOrCreate()) {
    is OwnIdentity.Ready -> own.identity
    OwnIdentity.Unavailable -> throw IOException("identity_unavailable")
    else -> throw TrustStoreException()
}

internal fun Controller.hostStateListener(op: Operation) = PairingListener { state -> onState(op, state) }

internal fun Controller.hostFailureStatus(failure: Exception): PairingStatus = when (failure) {
    is TurnUnavailableException -> PairingStatus.TURN_UNAVAILABLE
    is PairingTransportException -> when (failure.error) {
        PairingTransportError.CANCELLED -> PairingStatus.CANCELLED
        PairingTransportError.TIMEOUT -> PairingStatus.TIMED_OUT
        else -> PairingStatus.CONNECTION_ERROR
    }
    is PairingException -> statusFor(failure.code)
    is TrustStoreException -> PairingStatus.TRUST_ERROR
    else -> PairingStatus.FAILED
}

/** The person changed the server: nobody waits in the old one, and each device hears of the new room in its next session. */
internal fun Controller.dropRoomsOfOtherServers() = hosting.dropRoomsOfOtherServers(choices::current)
