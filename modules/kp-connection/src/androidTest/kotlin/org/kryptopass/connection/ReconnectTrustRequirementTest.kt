package org.kryptopass.connection

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.net.NetworkRules
import org.kryptopass.keystore.Keystore
import org.kryptopass.openpgp.OpenPgp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.LocalDecision

/** Public-controller regressions for reconnects after a profile reset or peer revocation. */
@RunWith(AndroidJUnit4::class)
class ReconnectTrustRequirementTest {
    @Test
    fun missingProfileRejectsValidLanReconnectWithoutCreatingIdentityOrTrustAndRemainsVisible() =
        withIsolatedProfile("absent") { context, profileId ->
            val ui = RecordingUi()
            val controller = ui.controller(context, profileId)
            try {
                assertEquals("initial profile lookup may report its legitimate absence", PairingStatus.NO_PROFILE, ui.awaitTerminal())

                val deviceBytes = DEVICE_ID_HEX.decodeHex()
                try {
                    val code = validLanReconnectCode(deviceBytes)
                    assertNull("the code is a good one", codeProblem(code))
                    assertEquals(PairingStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, code))
                    assertEquals(PairingStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, code))
                } finally {
                    deviceBytes.fill(0)
                }

                assertEquals(
                    ProfileState.ABSENT,
                    successfulValue(IdentityStore(context).profileState(profileId)),
                )
                val probeId = ByteArray(32) { (it + 1).toByte() }
                try {
                    val trust = TrustStore(context, profileId, probeId)
                    assertTrue(
                        "a reconnect rejection must not create the profile's trust database",
                        runCatching { trust.validateExistingProfile() }.exceptionOrNull() is TrustStoreException,
                    )
                } finally {
                    probeId.fill(0)
                }
                assertEquals(0, ui.sasRequestCount.get())
                assertNull("reconnect rejection cannot establish an authenticated session", controller.activeSession)
                assertNull("an absent profile has no device directory", controller.devices.value)
            } finally {
                controller.close()
            }
        }

    @Test
    fun reconnectForForgottenPeerRejectsWithoutReplacingIdentityOrStartingSession() =
        withIsolatedProfile("forgotten") { context, profileId ->
            val store = IdentityStore(context)
            val localIdentity = DeviceIdentity.generate()
            val forgottenPeer = DeviceIdentity.generate()
            val localIdBytes: ByteArray
            val peerIdBytes: ByteArray
            val trust: TrustStore
            try {
                val localPublic = localIdentity.publicIdentity()
                val peerPublic = forgottenPeer.publicIdentity()
                localIdBytes = localPublic.deviceId()
                peerIdBytes = peerPublic.deviceId()
                assertTrue("create the isolated profile identity", store.createNew(profileId, localIdentity) is SecurityResult.Success)

                trust = TrustStore(context, profileId, localIdBytes)
                trust.prepare()
                trust.commitTrustedPeer(peerPublic)
                assertTrue("fixture first has an authorized peer", trust.lookupTrustedPeer(peerIdBytes) != null)

                // Exercise the real trust-store revocation API without touching shared alias preferences.
                trust.forgetAuthorizedPeer(peerIdBytes)
                assertNull(trust.lookupTrustedPeer(peerIdBytes))
                trust.validateExistingProfile()
                assertTrue(trust.listAuthorizedPeers().isEmpty())
            } finally {
                localIdentity.close()
                forgottenPeer.close()
            }

            val ui = RecordingUi()
            val controller = ui.controller(context, profileId)
            try {
                assertEquals("controller loads the existing isolated profile", PairingStatus.PROFILE_READY, ui.awaitTerminal())
                val code = validLanReconnectCode(peerIdBytes)
                assertNull("the code is a good one", codeProblem(code))

                assertEquals(PairingStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, code))
                assertEquals(ProfileState.EXISTS, successfulValue(store.profileState(profileId)))
                assertNull("failed reconnect cannot restore the revoked peer", trust.lookupTrustedPeer(peerIdBytes))
                assertTrue("the controller's refreshed device list stays empty", controller.devices.value?.devices?.isEmpty() == true)
                assertEquals(0, ui.sasRequestCount.get())
                assertNull("the controller cannot install a session without trust", controller.activeSession)
            } finally {
                controller.close()
            }

            val loaded = store.loadExisting(profileId)
            assertTrue("the original profile identity remains decryptable", loaded is SecurityResult.Success)
            (loaded as SecurityResult.Success).value.use { preservedIdentity ->
                val preservedId = preservedIdentity.publicIdentity().deviceId()
                try {
                    assertTrue(
                        "the same identity survives a reconnect rejection after peer revocation",
                        localIdBytes.contentEquals(preservedId),
                    )
                } finally {
                    preservedId.fill(0)
                }
            }
            localIdBytes.fill(0)
            peerIdBytes.fill(0)
        }

    private fun connectAndAwaitResult(
        controller: Controller,
        code: String,
    ): PairingStatus {
        val end = CompletableFuture<PairingStatus>()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        // The one before may still be ending.
        while (controller.connect(code) { status, _ -> end.complete(status) } == null) {
            check(System.nanoTime() < until) { "busy" }
            Thread.sleep(20)
        }
        return end.get(10, TimeUnit.SECONDS)
    }

    private fun withIsolatedProfile(
        name: String,
        block: (Context, ProfileId) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val suffix = "$name-${UUID.randomUUID().toString().replace("-", "")}"
        val profileId = when (val parsed = ProfileId.parse(IdentityStore.TEST_PROFILE_PREFIX + suffix)) {
            is SecurityResult.Success -> parsed.value
            is SecurityResult.Failure -> error("generated test profile id is invalid")
        }
        assertTrue("nothing of the test before", resetProfile(context, profileId))
        try {
            block(context, profileId)
        } finally {
            assertTrue("nothing is left", resetProfile(context, profileId))
        }
    }

    private fun validLanReconnectCode(deviceId: ByteArray): String =
        org.kryptopass.core.ffi.encodePairingOffer(
            org.kryptopass.core.ffi.FfiPairingOffer(
                sessionId = "0102030405060708090a0b0c0d0e0f10".decodeHex(),
                invitation = null,
                reconnectDeviceId = deviceId.copyOf(),
                lan = listOf(
                    org.kryptopass.core.ffi.FfiLanEndpoint(byteArrayOf(192.toByte(), 168.toByte(), 1, 44), 41234.toUShort()),
                ),
                relayOrigin = null,
                room = null,
            ),
        )

    private fun <T> successfulValue(result: SecurityResult<T>): T = when (result) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> error("isolated profile storage operation failed: ${result.code}")
    }

    private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private class RecordingUi {
        val sasRequestCount = AtomicInteger()
        private lateinit var controller: Controller

        fun controller(context: Context, profileId: ProfileId) = Controller(
            context, KeystoreKeys(noKeys, OpenPgp(noKeys)),
            { sasRequestCount.incrementAndGet(); CompletableFuture.completedFuture(LocalDecision.REJECT) },
            DeviceNotes(context, profileId),
            FakeChoices(Choices(NetworkRules(vpnOnly = true, lanWithVpn = true, lanInterface = null), SignallingServer.DEFAULT, false)), profileId,
        ).also { controller = it }

        /** What the start of the controller finds. */
        fun awaitTerminal(): PairingStatus = runBlocking {
            withTimeout(10_000) { controller.status.first { it in TERMINAL_STATUSES } }
        }

        private companion object {
            val noKeys = Keystore.of(InstrumentationRegistry.getInstrumentation().targetContext)
        }
    }

    private companion object {
        const val DEVICE_ID_HEX = "d2b4b7adfdb0633ea90962c4595baf0f16e74e44ba651142baf16377550b732f"
        val TERMINAL_STATUSES = setOf(
            PairingStatus.NO_PROFILE, PairingStatus.PROFILE_READY, PairingStatus.PROFILE_ERROR, PairingStatus.TRUST_ERROR,
        )
    }
}
