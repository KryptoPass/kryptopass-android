package org.kryptopass.peers

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SessionPing
import java.util.concurrent.ExecutionException

/** A phone hosting another device: both ends are this implementation, over a memory link. */
class PairingHostTest {
    private val executor = Executors.newFixedThreadPool(2)
    private val hostIdentity = DeviceIdentity.generate()
    private val guestIdentity = DeviceIdentity.generate()
    private val hostTrust = MemoryTrustRepository(hostIdentity)
    private val guestTrust = MemoryTrustRepository(guestIdentity)
    private val sessionId = ByteArray(16) { (it + 1).toByte() }

    @After
    fun stop() {
        executor.shutdownNow()
    }

    private fun approving(seen: CompletableFuture<List<SasEmoji>>? = null, decision: LocalDecision = LocalDecision.ACCEPT) =
        LocalApproval { sas ->
            seen?.complete(sas)
            CompletableFuture.completedFuture(decision)
        }

    private fun <T> result(future: java.util.concurrent.Future<T>): T = future.get(30, TimeUnit.SECONDS)

    private fun code(future: java.util.concurrent.Future<*>): PairingErrorCode {
        val failure = assertThrows(ExecutionException::class.java) { future.get(30, TimeUnit.SECONDS) }
        return (failure.cause as PairingException).code
    }

    private fun host(
        hosted: HostedInvitation,
        transport: PairingTransport,
        approval: LocalApproval = approving(),
    ) = executor.submit<EstablishedSession> {
        PairingClient(hostIdentity).hostPairing(
            hosted, sessionId, transport, hostTrust, approval, PairingCancellation(), 20_000,
        )
    }

    private fun guest(
        invitation: PairingInvitation,
        transport: PairingTransport,
        approval: LocalApproval = approving(),
    ) = executor.submit<EstablishedSession> {
        PairingClient(guestIdentity).pair(
            invitation, sessionId, transport, guestTrust, approval, PairingCancellation(), 20_000,
        )
    }

    /** What the guest scans: the invitation as it travels in a QR code. */
    private fun scanned(hosted: HostedInvitation) = PairingInvitation.fromQrBytes(hosted.invitation.toQrBytes())

    @Test
    fun aHostAndAGuestPairAndTrustEachOtherAfterComparingTheSameSas() {
        val hosted = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val hostSas = CompletableFuture<List<SasEmoji>>()
        val guestSas = CompletableFuture<List<SasEmoji>>()
        val hostSide = host(hosted, link.right, approving(hostSas))
        val guestSide = guest(scanned(hosted), link.left, approving(guestSas))

        val hostSession = result(hostSide)
        val guestSession = result(guestSide)

        assertEquals(guestSas.get(), hostSas.get())
        assertEquals(7, hostSas.get().size)
        assertNotNull(hostTrust.lookupTrustedPeer(guestIdentity.publicIdentity().deviceId()))
        assertNotNull(guestTrust.lookupTrustedPeer(hostIdentity.publicIdentity().deviceId()))
        assertArrayEquals(guestIdentity.publicIdentity().deviceId(), hostSession.peer.deviceId())
        assertArrayEquals(hostIdentity.publicIdentity().deviceId(), guestSession.peer.deviceId())
        hostSession.close()
        guestSession.close()
    }

    @Test
    fun theEstablishedSessionCarriesMessagesBothWays() {
        val hosted = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val hostSide = host(hosted, link.right)
        val guestSide = guest(scanned(hosted), link.left)
        val hostSession = result(hostSide)
        val guestSession = result(guestSide)

        val nonce = 7L
        guestSession.sendMessage(MessageType.MESSAGE_TYPE_SESSION_PING, SessionPing(nonce = nonce))
        assertEquals(MessageType.MESSAGE_TYPE_SESSION_PING, hostSession.receiveMessage(5_000)?.messageType)
        hostSession.sendMessage(MessageType.MESSAGE_TYPE_SESSION_PING, SessionPing(nonce = nonce))
        assertEquals(MessageType.MESSAGE_TYPE_SESSION_PING, guestSession.receiveMessage(5_000)?.messageType)
        hostSession.close()
        guestSession.close()
    }

    @Test
    fun anInvitationIsSpentByItsFirstAttempt() {
        val hosted = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val first = host(hosted, link.right)
        val guestSide = guest(scanned(hosted), link.left)
        result(first).close()
        result(guestSide).close()

        val again = PeerMemoryLink.pair()
        assertEquals(PairingErrorCode.INVALID_INPUT, code(host(hosted, again.right)))
    }

    @Test
    fun aGuestWithAnotherInvitationIsRefusedAndNothingIsTrusted() {
        val hosted = HostedInvitation.issue(60_000)
        val other = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val hostSide = host(hosted, link.right)
        val guestSide = guest(scanned(other), link.left)
        assertEquals(PairingErrorCode.INVALID_INPUT, code(hostSide))
        link.right.close()
        code(guestSide)
        assertNull(hostTrust.lookupTrustedPeer(guestIdentity.publicIdentity().deviceId()))
        assertNull(guestTrust.lookupTrustedPeer(hostIdentity.publicIdentity().deviceId()))
    }

    @Test
    fun aHostRejectingTheSasTrustsNoOne() {
        val hosted = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val hostSide = host(hosted, link.right, approving(decision = LocalDecision.REJECT))
        val guestSide = guest(scanned(hosted), link.left)
        assertEquals(PairingErrorCode.REJECTED, code(hostSide))
        code(guestSide)
        assertNull(hostTrust.lookupTrustedPeer(guestIdentity.publicIdentity().deviceId()))
        assertNull(guestTrust.lookupTrustedPeer(hostIdentity.publicIdentity().deviceId()))
    }

    @Test
    fun anExpiredInvitationIsNotHosted() {
        val hosted = HostedInvitation.issue(1, System.currentTimeMillis() - 10_000)
        val link = PeerMemoryLink.pair()
        assertEquals(PairingErrorCode.EXPIRED, code(host(hosted, link.right)))
    }

    @Test
    fun invitationsAreSingleUseUniqueAndBounded() {
        val first = HostedInvitation.issue(60_000)
        val second = HostedInvitation.issue(60_000)
        assertFalse(first.invitation.inviteId().contentEquals(second.invitation.inviteId()))
        assertTrue(first.consume())
        assertFalse(first.consume())
        assertThrows(IllegalArgumentException::class.java) { HostedInvitation.issue(11 * 60_000) }
        assertThrows(IllegalArgumentException::class.java) { HostedInvitation.issue(0) }
    }

    @Test
    fun aKnownPeerReconnectsToTheHostWithoutSas() {
        val hosted = HostedInvitation.issue(60_000)
        val link = PeerMemoryLink.pair()
        val hostSide = host(hosted, link.right)
        val guestSide = guest(scanned(hosted), link.left)
        result(hostSide).close()
        result(guestSide).close()

        val again = PeerMemoryLink.pair()
        val hostAgain = executor.submit<EstablishedSession> {
            PairingClient(hostIdentity).hostReconnect(
                guestIdentity.publicIdentity(), sessionId, again.right, hostTrust, PairingCancellation(), 20_000,
            )
        }
        val guestAgain = executor.submit<EstablishedSession> {
            PairingClient(guestIdentity).reconnect(
                hostIdentity.publicIdentity(), sessionId, again.left, guestTrust, PairingCancellation(), 20_000,
            )
        }
        assertArrayEquals(guestIdentity.publicIdentity().deviceId(), result(hostAgain).peer.deviceId())
        assertArrayEquals(hostIdentity.publicIdentity().deviceId(), result(guestAgain).peer.deviceId())
    }

    @Test
    fun anUnknownDeviceCannotReconnect() {
        val stranger = DeviceIdentity.generate()
        val strangerTrust = MemoryTrustRepository(stranger)
        strangerTrust.commitTrustedPeer(hostIdentity.publicIdentity())
        hostTrust.commitTrustedPeer(guestIdentity.publicIdentity())
        val link = PeerMemoryLink.pair()
        val hostSide = executor.submit<EstablishedSession> {
            PairingClient(hostIdentity).hostReconnect(
                guestIdentity.publicIdentity(), sessionId, link.right, hostTrust, PairingCancellation(), 20_000,
            )
        }
        val strangerSide = executor.submit<EstablishedSession> {
            PairingClient(stranger).reconnect(
                hostIdentity.publicIdentity(), sessionId, link.left, strangerTrust, PairingCancellation(), 20_000,
            )
        }
        assertEquals(PairingErrorCode.IDENTITY_MISMATCH, code(hostSide))
        link.right.close()
        code(strangerSide)
    }
}
