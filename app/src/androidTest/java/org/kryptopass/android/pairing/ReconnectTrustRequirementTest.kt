package org.kryptopass.android.pairing

import android.content.Context
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LocalDecision

/** Public-controller regressions for reconnects after a profile reset or peer revocation. */
@RunWith(AndroidJUnit4::class)
class ReconnectTrustRequirementTest {
    @Test
    fun missingProfileRejectsValidLanReconnectWithoutCreatingIdentityOrTrustAndRemainsVisible() =
        withIsolatedProfile("absent") { context, profileId ->
            val ui = RecordingUi()
            val controller = DebugPairingController(
                context = context,
                ui = ui,
                instrumentedTestProfile = profileId,
            )
            try {
                assertEquals("initial profile lookup may report its legitimate absence", PairingLabUiStatus.NO_PROFILE, ui.awaitTerminal())

                val deviceBytes = DEVICE_ID_HEX.decodeHex()
                try {
                    val code = validLanReconnectCode(deviceBytes)
                    val preview = controller.inspectInvitation(code)
                    assertTrue("the controller accepts this as a LAN reconnect QR", preview?.reconnect == true)
                    assertEquals(PairingLabUiStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, ui, code))
                    assertEquals(PairingLabUiStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, ui, code))
                } finally {
                    deviceBytes.fill(0)
                }

                assertEquals(
                    DebugProfileState.ABSENT,
                    successfulValue(DebugPairingIdentityStore(context).profileState(profileId)),
                )
                val probeId = ByteArray(32) { (it + 1).toByte() }
                try {
                    val trust = DebugTrustRepository(context, profileId, probeId)
                    assertTrue(
                        "a reconnect rejection must not create the profile's trust database",
                        runCatching { trust.validateExistingProfile() }.exceptionOrNull() is DebugTrustStoreException,
                    )
                } finally {
                    probeId.fill(0)
                }
                assertEquals(0, ui.sasRequestCount.get())
                assertNull("reconnect rejection cannot establish an authenticated session", controller.sessionHandle())
                assertNull("an absent profile has no device directory", controller.devicesSnapshot())
            } finally {
                controller.close()
            }
        }

    @Test
    fun reconnectForForgottenPeerRejectsWithoutReplacingIdentityOrStartingSession() =
        withIsolatedProfile("forgotten") { context, profileId ->
            val store = DebugPairingIdentityStore(context)
            val localIdentity = LabIdentity.generate()
            val forgottenPeer = LabIdentity.generate()
            val localIdBytes: ByteArray
            val peerIdBytes: ByteArray
            val trust: DebugTrustRepository
            try {
                val localPublic = localIdentity.publicIdentity()
                val peerPublic = forgottenPeer.publicIdentity()
                localIdBytes = localPublic.deviceId()
                peerIdBytes = peerPublic.deviceId()
                assertTrue("create the isolated profile identity", store.createNew(profileId, localIdentity) is SecurityResult.Success)

                trust = DebugTrustRepository(context, profileId, localIdBytes)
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
            val controller = DebugPairingController(
                context = context,
                ui = ui,
                instrumentedTestProfile = profileId,
            )
            try {
                assertEquals("controller loads the existing isolated profile", PairingLabUiStatus.PROFILE_READY, ui.awaitTerminal())
                val code = validLanReconnectCode(peerIdBytes)
                val preview = controller.inspectInvitation(code)
                assertTrue("the controller accepts this as a LAN reconnect QR", preview?.reconnect == true)

                assertEquals(PairingLabUiStatus.NEEDS_PAIRING, connectAndAwaitResult(controller, ui, code))
                assertEquals(DebugProfileState.EXISTS, successfulValue(store.profileState(profileId)))
                assertNull("failed reconnect cannot restore the revoked peer", trust.lookupTrustedPeer(peerIdBytes))
                assertTrue("the controller's refreshed device list stays empty", controller.devicesSnapshot()?.devices?.isEmpty() == true)
                assertEquals(0, ui.sasRequestCount.get())
                assertNull("the controller cannot install a session without trust", controller.sessionHandle())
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
        controller: DebugPairingController,
        ui: RecordingUi,
        code: String,
    ): PairingLabUiStatus {
        controller.connect(code = code, reconnect = true)
        return ui.awaitConnectResult()
    }

    private fun withIsolatedProfile(
        name: String,
        block: (Context, ProfileId) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val suffix = "$name-${UUID.randomUUID().toString().replace("-", "")}"
        val profileId = when (val parsed = ProfileId.parse(DebugPairingIdentityStore.TEST_PROFILE_PREFIX + suffix)) {
            is SecurityResult.Success -> parsed.value
            is SecurityResult.Failure -> error("generated test profile id is invalid")
        }
        assertTrue("test profile pre-cleanup is restricted to its unique prefix", DebugPairingTestReset.reset(context, suffix))
        try {
            block(context, profileId)
        } finally {
            assertTrue("test profile cleanup is restricted to its unique prefix", DebugPairingTestReset.reset(context, suffix))
        }
    }

    private fun validLanReconnectCode(deviceId: ByteArray): String {
        val json = """{"v":1,"host":"192.168.1.44","port":41234,"session":"0102030405060708090a0b0c0d0e0f10","kind":"reconnect","data":"${deviceId.toLowerHex()}"}"""
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        return try {
            "kplan1:" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } finally {
            bytes.fill(0)
        }
    }

    private fun <T> successfulValue(result: SecurityResult<T>): T = when (result) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> error("isolated profile storage operation failed: ${result.code}")
    }

    private fun ByteArray.toLowerHex(): String = joinToString(separator = "") { "%02x".format(it) }

    private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private class RecordingUi : DebugPairingController.Ui {
        private val statuses = LinkedBlockingQueue<PairingLabUiStatus>()
        val sasRequestCount = AtomicInteger()

        override fun onStatus(status: PairingLabUiStatus) {
            statuses.offer(status)
        }

        override fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision> {
            sasRequestCount.incrementAndGet()
            return CompletableFuture.completedFuture(LocalDecision.REJECT)
        }

        fun awaitTerminal(): PairingLabUiStatus = awaitStatus(TERMINAL_STATUSES)

        fun awaitConnectResult(): PairingLabUiStatus = awaitStatus(CONNECT_RESULT_STATUSES)

        private fun awaitStatus(terminals: Set<PairingLabUiStatus>): PairingLabUiStatus {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) error("timed out waiting for controller status; last observed statuses: ${observed.joinToString()}")
                val status = statuses.poll(remaining, TimeUnit.NANOSECONDS)
                    ?: error("timed out waiting for controller status; last observed statuses: ${observed.joinToString()}")
                observed += status
                if (status in terminals) return status
            }
        }

        private val observed = ArrayList<PairingLabUiStatus>()
    }

    private companion object {
        const val DEVICE_ID_HEX = "d2b4b7adfdb0633ea90962c4595baf0f16e74e44ba651142baf16377550b732f"
        val TERMINAL_STATUSES = setOf(
            PairingLabUiStatus.NO_PROFILE,
            PairingLabUiStatus.PROFILE_READY,
            PairingLabUiStatus.PROFILE_ERROR,
            PairingLabUiStatus.TRUST_ERROR,
            PairingLabUiStatus.TRUSTED,
            PairingLabUiStatus.RECONNECTED,
            PairingLabUiStatus.REJECTED,
            PairingLabUiStatus.EXPIRED,
            PairingLabUiStatus.CANCELLED,
            PairingLabUiStatus.TIMED_OUT,
            PairingLabUiStatus.INVALID_CODE,
            PairingLabUiStatus.WRONG_DEVICE,
            PairingLabUiStatus.NEEDS_PAIRING,
            PairingLabUiStatus.FAILED,
            PairingLabUiStatus.CONNECTION_ERROR,
        )
        val CONNECT_RESULT_STATUSES = TERMINAL_STATUSES - PairingLabUiStatus.PROFILE_READY
    }
}
