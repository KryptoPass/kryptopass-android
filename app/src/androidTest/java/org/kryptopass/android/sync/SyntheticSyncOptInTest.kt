package org.kryptopass.android.sync

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okio.ByteString.Companion.toByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.pairing.DebugPairingController
import org.kryptopass.android.pairing.DebugPairingIdentityStore
import org.kryptopass.android.pairing.DebugTrustRepository
import org.kryptopass.android.pairing.PairingLabUiStatus
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LabPublicIdentity
import org.kryptopass.pairinglab.LocalDecision
import org.kryptopass.sync.Operation
import org.kryptopass.sync.SyncException

/** Opt-in, persistence and profile-binding contracts for the public synthetic Sync vault. */
@RunWith(AndroidJUnit4::class)
class SyntheticSyncOptInTest {
    @Test
    fun preparedVaultSyncRepositorySurvivesOptInCyclesAndKeepsLedgerDurable() = withEnvironment { env ->
        val trustedPeer = LabIdentity.generate()
        var sync: DebugVaultSync? = null
        var reopenedSync: DebugVaultSync? = null
        var localIdentity: LabIdentity? = null
        try {
            val fingerprint = "A".repeat(40)
            val peerPublic = trustedPeer.publicIdentity()
            val peerId = deviceId(peerPublic)
            val (profile, trust) = env.createProfile("repository-opt-in-cycles", peerPublic)
            val vaultSync = DebugVaultSync(env.context, profile).also { sync = it }

            val prepared = onWorker { vaultSync.repositoryForEnabling(peerId, fingerprint) }
            val preparedAgain = onWorker { vaultSync.repositoryForEnabling(peerId, fingerprint) }
            assertSame("repeated preparation must keep the same adapter identity", prepared, preparedAgain)
            assertEquals(fingerprint, prepared.openPgpFingerprint)
            assertEquals(listOf(peerId), env.authorizedDeviceIds(trust))
            assertNull("preparing does not enable the trusted peer", onWorker { vaultSync.enabledFingerprint(peerId) })
            assertNull("preparing alone does not publish a selectable vault repository",
                onWorker { vaultSync.repository(fingerprint) })

            val firstBinding = onWorker { vaultSync.enable(peerId, fingerprint) }
            assertEquals(fingerprint, onWorker { vaultSync.enabledFingerprint(peerId) })
            assertSame("the enabled repository lookup must reuse the prepared adapter", prepared,
                onWorker { vaultSync.repository(fingerprint) })
            assertNull("a different OpenPGP fingerprint cannot select this ledger",
                onWorker { vaultSync.repository("B".repeat(40)) })

            // Persist a signed, opaque test revision without using a real vault key or payload.
            localIdentity = assertSuccess(DebugPairingIdentityStore(env.context).loadExisting(profile))
            val recordId = ByteArray(16) { (it + 1).toByte() }.toByteString()
            onWorker {
                firstBinding.ledger.appendLocal(
                    PairingSyncIdentity(checkNotNull(localIdentity)),
                    recordId,
                    emptyList(),
                    Operation.WRITE,
                    "synthetic repository lifecycle revision".encodeUtf8(),
                )
            }
            assertEquals(1, prepared.revisionCount())
            assertTrue("the isolated ledger file exists after its first revision",
                env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            onWorker { vaultSync.disable(peerId) }
            assertNull("disable removes only this peer's opt-in", onWorker { vaultSync.enabledFingerprint(peerId) })
            assertNull("a disabled peer cannot select the vault repository", onWorker { vaultSync.repository(fingerprint) })
            assertEquals("the borrowed repository still sees the durable revision", 1, prepared.revisionCount())
            assertTrue("disable preserves the ledger database",
                env.ledgerDirectory.listFiles()?.any { it.isFile } == true)
            assertEquals("disable does not revoke pairing trust", listOf(peerId), env.authorizedDeviceIds(trust))

            val reenabledBinding = onWorker { vaultSync.enable(peerId, fingerprint) }
            assertSame("reactivation reuses the profile's cached ledger binding", firstBinding, reenabledBinding)
            assertEquals(fingerprint, onWorker { vaultSync.enabledFingerprint(peerId) })
            assertSame("preparation after reactivation keeps the original adapter", prepared,
                onWorker { vaultSync.repositoryForEnabling(peerId, fingerprint) })
            assertSame("repository lookup after reactivation keeps the original adapter", prepared,
                onWorker { vaultSync.repository(fingerprint) })
            assertNull("reactivation does not change the ledger's fingerprint binding",
                onWorker { vaultSync.repository("B".repeat(40)) })
            assertEquals(1, prepared.revisionCount())
            assertEquals("reactivation leaves the trusted peer unchanged", listOf(peerId), env.authorizedDeviceIds(trust))

            onWorker { vaultSync.close() }
            sync = null
            val reopened = DebugVaultSync(env.context, profile).also { reopenedSync = it }
            val reopenedRepository = onWorker { reopened.repository(fingerprint) }
            assertNotNull("a fresh owner can reopen the still-enabled durable ledger", reopenedRepository)
            assertNotSame("a closed owner's adapter is not reused", prepared, reopenedRepository)
            assertEquals(1, checkNotNull(reopenedRepository).revisionCount())
            assertEquals(fingerprint, checkNotNull(reopenedRepository).openPgpFingerprint)
            assertEquals(listOf(peerId), env.authorizedDeviceIds(trust))
        } finally {
            reopenedSync?.let { runCatching { onWorker { it.close() } } }
            sync?.let { runCatching { onWorker { it.close() } } }
            localIdentity?.close()
            trustedPeer.close()
        }
    }

    @Test
    fun existingBindingDoesNotCreateLedgerAndUntrustedPeerCannotEnable() = withEnvironment { env ->
        val trustedPeer = LabIdentity.generate()
        val untrustedPeer = LabIdentity.generate()
        try {
            val trustedPublic = trustedPeer.publicIdentity()
            val trustedDeviceId = deviceId(trustedPublic)
            val untrustedDeviceId = deviceId(untrustedPeer.publicIdentity())
            val (profile, trust) = env.createProfile("no-binding", trustedPublic)
            val vault = env.newVault(profile)

            assertNull(onWorker { vault.existingBinding(trustedDeviceId) })
            val disabled = onWorker { vault.snapshot(trustedDeviceId, "before-opt-in") }
            assertFalse(disabled.enabled)
            assertEquals(0, disabled.revisionCount)
            assertTrue(disabled.entries.isEmpty())
            assertFalse("lookup must not create an opt-in marker", env.markerFile(profile, trustedDeviceId).exists())
            assertFalse("lookup must not create a Sync ledger", env.ledgerDirectory.exists())

            val failure = captureFailure {
                onWorker { vault.enable(untrustedDeviceId) }
            }
            assertTrue("an untrusted peer cannot opt in", failure is IllegalStateException)
            assertEquals(listOf(trustedDeviceId), env.authorizedDeviceIds(trust))
            assertFalse("rejecting a peer cannot create the Sync ledger", env.ledgerDirectory.exists())
        } finally {
            trustedPeer.close()
            untrustedPeer.close()
        }
    }

    @Test
    fun explicitEnableCreatesDecryptableLedgerAndReopenPreservesEditsAndTombstone() = withEnvironment { env ->
        val peer = LabIdentity.generate()
        try {
            val peerDeviceId = deviceId(peer.publicIdentity())
            val (profile, _) = env.createProfile("lifecycle", peer.publicIdentity())
            var vault = env.newVault(profile)

            assertNull(onWorker { vault.existingBinding(peerDeviceId) })
            onWorker { vault.enable(peerDeviceId) }
            onWorker { vault.mutate(peerDeviceId, "create", null) }

            val created = onWorker { vault.snapshot(peerDeviceId, "created") }
            assertTrue(created.enabled)
            assertEquals(1, created.revisionCount)
            val initialEntry = created.entries.single()
            assertEquals(LocalEntryKind.LOGIN, initialEntry.kind)
            assertEquals("synthetic@example.invalid", initialEntry.username)
            assertEquals("synthetic-android-password", initialEntry.password)
            assertTrue(initialEntry.isEditable)
            assertEquals(1, initialEntry.expectedSyncHeads.size)

            env.closeVault(vault)
            vault = env.newVault(profile)
            assertNotNull(onWorker { vault.existingBinding(peerDeviceId) })
            val reopened = onWorker { vault.snapshot(peerDeviceId, "reopened") }
            assertTrue(reopened.enabled)
            assertEquals(1, reopened.revisionCount)
            assertEquals("synthetic-android-password", reopened.entries.single().password)

            val recordId = reopened.entries.single().id
            onWorker { vault.mutate(peerDeviceId, "edit", recordId) }
            val edited = onWorker { vault.snapshot(peerDeviceId, "edited") }
            assertEquals(2, edited.revisionCount)
            assertEquals("synthetic-android-password-edited", edited.entries.single().password)
            assertEquals(1, edited.entries.single().expectedSyncHeads.size)

            onWorker { vault.mutate(peerDeviceId, "delete", recordId) }
            val deleted = onWorker { vault.snapshot(peerDeviceId, "deleted") }
            assertEquals("the immutable history remains after a tombstone", 3, deleted.revisionCount)
            assertEquals(1, deleted.entries.size)
            assertTrue(deleted.entries.single().isTombstone)
            assertFalse(deleted.entries.single().isEditable)

            env.closeVault(vault)
            vault = env.newVault(profile)
            val reopenedTombstone = onWorker { vault.snapshot(peerDeviceId, "reopened-tombstone") }
            assertEquals(3, reopenedTombstone.revisionCount)
            assertTrue(reopenedTombstone.entries.single().isTombstone)
        } finally {
            peer.close()
        }
    }

    @Test
    fun forgettingPeerRevokesOnlyItsOptInAndRetrustRequiresExplicitEnable() = withEnvironment { env ->
        val forgottenPeer = LabIdentity.generate()
        val otherPeer = LabIdentity.generate()
        var controller: DebugPairingController? = null
        try {
            val forgottenPublic = forgottenPeer.publicIdentity()
            val forgottenId = deviceId(forgottenPublic)
            val otherPublic = otherPeer.publicIdentity()
            val otherId = deviceId(otherPublic)
            val (profile, trust) = env.createProfile("revoke-peer", forgottenPublic)
            trust.commitTrustedPeer(otherPublic)
            // Startup clears markers owned by any prior process, so install this owner first.
            val ui = RecordingControllerUi()
            val pairingController = DebugPairingController(
                context = env.context,
                ui = ui,
                instrumentedTestProfile = profile,
            )
            controller = pairingController
            assertEquals(PairingLabUiStatus.PROFILE_READY, ui.awaitStatus(PairingLabUiStatus.PROFILE_READY))
            assertEquals(
                setOf(forgottenId, otherId),
                pairingController.devicesSnapshot()?.devices?.map { it.deviceId }?.toSet(),
            )

            val vault = env.newVault(profile)
            onWorker { vault.enable(forgottenId) }
            onWorker { vault.enable(otherId) }
            onWorker { vault.mutate(forgottenId, "create", null) }
            val before = onWorker { vault.snapshot(forgottenId, "before-forget") }
            assertEquals(1, before.revisionCount)
            assertTrue(env.markerFile(profile, forgottenId).isFile)
            assertTrue(env.markerFile(profile, otherId).isFile)

            // Exercise the real controller maintenance path on this isolated profile.
            assertTrue("the target marker exists immediately before forget", env.markerFile(profile, forgottenId).isFile)
            pairingController.forgetDevice(forgottenId)
            assertEquals(
                "forget completes its maintenance operation",
                PairingLabUiStatus.PROFILE_READY,
                ui.awaitStatus(PairingLabUiStatus.PROFILE_READY),
            )
            assertEquals(
                "controller refresh keeps the other peer",
                setOf(otherId),
                pairingController.devicesSnapshot()?.devices?.map { it.deviceId }?.toSet(),
            )

            val forgottenBytes = forgottenId.copyBytes()
            try {
                assertNull(trust.lookupTrustedPeer(forgottenBytes))
                trust.commitTrustedPeer(forgottenPublic)
                assertNotNull(trust.lookupTrustedPeer(forgottenBytes))
            } finally {
                forgottenBytes.fill(0)
            }
            assertFalse("forget removes only this peer's opt-in marker", env.markerFile(profile, forgottenId).exists())
            assertTrue("another peer keeps its independent opt-in", env.markerFile(profile, otherId).isFile)

            // A fresh vault instance proves the forgotten peer is not silently opted back in.
            env.closeVault(vault)
            val reopened = env.newVault(profile)
            assertNull(onWorker { reopened.existingBinding(forgottenId) })
            assertNotNull("the other peer remains opted in", onWorker { reopened.existingBinding(otherId) })
            val otherSnapshot = onWorker { reopened.snapshot(otherId, "other-peer-after-forget") }
            assertTrue(otherSnapshot.enabled)
            assertEquals(1, otherSnapshot.revisionCount)
            assertEquals("synthetic-android-password", otherSnapshot.entries.single().password)

            val disabledSnapshot = onWorker { reopened.snapshot(forgottenId, "forgotten-peer-disabled") }
            assertFalse(disabledSnapshot.enabled)
            assertEquals(0, disabledSnapshot.revisionCount)
            assertTrue("revocation preserves the shared ledger file", env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            onWorker { reopened.enable(forgottenId) }
            val explicitlyEnabled = onWorker { reopened.snapshot(forgottenId, "explicitly-enabled-again") }
            assertTrue(explicitlyEnabled.enabled)
            assertEquals(1, explicitlyEnabled.revisionCount)
            assertEquals("synthetic-android-password", explicitlyEnabled.entries.single().password)
        } finally {
            controller?.close()
            forgottenPeer.close()
            otherPeer.close()
        }
    }

    @Test
    fun newControllerRevokesPreviousOptInAndPreservesLedgerData() = withEnvironment { env ->
        val peer = LabIdentity.generate()
        var controller: DebugPairingController? = null
        try {
            val peerPublic = peer.publicIdentity()
            val peerId = deviceId(peerPublic)
            val (profile, _) = env.createProfile("startup-opt-in-reset", peerPublic)
            var vault = env.newVault(profile)
            onWorker { vault.enable(peerId) }
            onWorker { vault.mutate(peerId, "create", null) }
            env.closeVault(vault)
            assertTrue("the previous owner left its durable marker", env.markerFile(profile, peerId).isFile)
            assertTrue("the previous owner's ledger remains", env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            val (unrelatedProfile, _) = env.createProfile("unrelated-controller")
            val unrelatedUi = RecordingControllerUi()
            val unrelatedController = DebugPairingController(
                context = env.context,
                ui = unrelatedUi,
                instrumentedTestProfile = unrelatedProfile,
            )
            try {
                assertEquals(
                    PairingLabUiStatus.PROFILE_READY,
                    unrelatedUi.awaitStatus(PairingLabUiStatus.PROFILE_READY),
                )
                assertTrue(
                    "a controller for another profile preserves the previous profile's marker",
                    env.markerFile(profile, peerId).isFile,
                )
            } finally {
                unrelatedController.close()
            }
            assertTrue(
                "closing another profile also preserves this profile's marker",
                env.markerFile(profile, peerId).isFile,
            )

            val ui = RecordingControllerUi()
            val pairingController = DebugPairingController(
                context = env.context,
                ui = ui,
                instrumentedTestProfile = profile,
            )
            controller = pairingController
            assertEquals(PairingLabUiStatus.PROFILE_READY, ui.awaitStatus(PairingLabUiStatus.PROFILE_READY))

            assertFalse("a new controller owner revokes the stale marker", env.markerFile(profile, peerId).exists())
            assertTrue("startup cleanup preserves the ledger file", env.ledgerDirectory.listFiles()?.any { it.isFile } == true)
            vault = env.newVault(profile)
            assertNull(onWorker { vault.existingBinding(peerId) })
            val disabled = onWorker { vault.snapshot(peerId, "after-controller-startup") }
            assertFalse(disabled.enabled)
            assertEquals(0, disabled.revisionCount)

            onWorker { vault.enable(peerId) }
            val restored = onWorker { vault.snapshot(peerId, "after-explicit-startup-reenable") }
            assertTrue(restored.enabled)
            assertEquals(1, restored.revisionCount)
            assertEquals("synthetic-android-password", restored.entries.single().password)
        } finally {
            controller?.close()
            peer.close()
        }
    }

    @Test
    fun resetOptInsInvalidatesBorrowedLedgerAndPreservesItsData() = withEnvironment { env ->
        val peer = LabIdentity.generate()
        try {
            val peerId = deviceId(peer.publicIdentity())
            val (profile, _) = env.createProfile("reset-opt-ins", peer.publicIdentity())
            val vault = env.newVault(profile)
            val oldBinding = onWorker { vault.enable(peerId) }
            onWorker { vault.mutate(peerId, "create", null) }
            assertEquals(1, onWorker { oldBinding.ledger.revisionCount() })

            onWorker { vault.resetOptIns() }

            assertFalse("reset clears the peer's durable opt-in", env.markerFile(profile, peerId).exists())
            assertNull(onWorker { vault.existingBinding(peerId) })
            val staleHandleFailure = captureFailure {
                onWorker { oldBinding.ledger.revisionCount() }
            }
            assertTrue("reset closes the borrowed ledger handle", staleHandleFailure is SyncException)
            assertTrue("reset retains the ledger database", env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            val newBinding = onWorker { vault.enable(peerId) }
            assertNotSame("explicit opt-in opens a fresh binding", oldBinding, newBinding)
            val restored = onWorker { vault.snapshot(peerId, "after-reset-reenable") }
            assertTrue(restored.enabled)
            assertEquals(1, restored.revisionCount)
            assertEquals("synthetic-android-password", restored.entries.single().password)
        } finally {
            peer.close()
        }
    }

    @Test
    fun stopOptInsRejectsLateEnableAndRequiresOptInAfterReopen() = withEnvironment { env ->
        val peer = LabIdentity.generate()
        try {
            val peerId = deviceId(peer.publicIdentity())
            val (profile, _) = env.createProfile("stop-opt-ins", peer.publicIdentity())
            var vault = env.newVault(profile)
            val binding = onWorker { vault.enable(peerId) }
            onWorker { vault.mutate(peerId, "create", null) }

            onWorker { vault.stopOptIns() }

            assertFalse("stop clears every durable opt-in", env.markerFile(profile, peerId).exists())
            assertEquals("stop keeps the borrowed ledger open until close", 1, onWorker { binding.ledger.revisionCount() })
            val lateEnableFailure = captureFailure {
                onWorker { vault.enable(peerId) }
            }
            assertTrue(lateEnableFailure is IllegalStateException)
            assertEquals("synthetic_sync_closed", lateEnableFailure?.message)
            assertTrue("stop preserves the ledger database", env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            env.closeVault(vault)
            val closedHandleFailure = captureFailure {
                onWorker { binding.ledger.revisionCount() }
            }
            assertTrue("close finally invalidates borrowed ledger handles", closedHandleFailure is SyncException)

            vault = env.newVault(profile)
            assertNull("reopen requires a new explicit opt-in", onWorker { vault.existingBinding(peerId) })
            val disabled = onWorker { vault.snapshot(peerId, "after-stop-reopen") }
            assertFalse(disabled.enabled)
            assertEquals(0, disabled.revisionCount)
            assertTrue(env.ledgerDirectory.listFiles()?.any { it.isFile } == true)

            onWorker { vault.enable(peerId) }
            val restored = onWorker { vault.snapshot(peerId, "after-stop-explicit-enable") }
            assertTrue(restored.enabled)
            assertEquals(1, restored.revisionCount)
            assertEquals("synthetic-android-password", restored.entries.single().password)
        } finally {
            peer.close()
        }
    }

    @Test
    fun profileMarkerMismatchDoesNotAutoTrustOrOpenAnotherProfile() = withEnvironment { env ->
        val peer = LabIdentity.generate()
        try {
            val peerPublic = peer.publicIdentity()
            val peerDeviceId = deviceId(peerPublic)
            val (firstProfile, _) = env.createProfile("marker-owner", peerPublic)
            val firstVault = env.newVault(firstProfile)
            onWorker { firstVault.enable(peerDeviceId) }
            assertTrue(env.markerFile(firstProfile, peerDeviceId).isFile)
            env.closeVault(firstVault)

            val (secondProfile, secondTrust) = env.createProfile("marker-other-profile")
            val secondVault = env.newVault(secondProfile)
            val untrustedFailure = captureFailure {
                onWorker { secondVault.existingBinding(peerDeviceId) }
            }
            assertTrue("profile lookup cannot create peer trust", untrustedFailure is IllegalStateException)
            assertTrue(env.authorizedDeviceIds(secondTrust).isEmpty())

            // The explicit test trust transition lets lookup reach the profile-bound marker.
            secondTrust.commitTrustedPeer(peerPublic)
            assertEquals(listOf(peerDeviceId), env.authorizedDeviceIds(secondTrust))
            assertFalse(env.markerFile(secondProfile, peerDeviceId).exists())
            env.copyMarker(firstProfile, secondProfile, peerDeviceId)
            val mismatchFailure = captureFailure {
                onWorker { secondVault.existingBinding(peerDeviceId) }
            }
            assertTrue(mismatchFailure is IllegalStateException)
            assertEquals("synthetic_sync_binding_mismatch", mismatchFailure?.message)
            assertEquals(
                "marker mismatch must not add any peer trust",
                listOf(peerDeviceId),
                env.authorizedDeviceIds(secondTrust),
            )
        } finally {
            peer.close()
        }
    }

    private inner class TestEnvironment(
        val context: Context,
        private val root: File,
    ) {
        val ledgerDirectory = File(root, LEDGER_DIRECTORY)
        private val profiles = mutableListOf<ProfileId>()
        private val vaults = mutableListOf<DebugSyntheticSyncVault>()

        fun createProfile(
            label: String,
            trustedPeer: LabPublicIdentity? = null,
        ): Pair<ProfileId, DebugTrustRepository> {
            val profile = when (
                val parsed = ProfileId.parse(
                    DebugPairingIdentityStore.TEST_PROFILE_PREFIX +
                        "$label-${UUID.randomUUID().toString().replace("-", "")}",
                )
            ) {
                is SecurityResult.Success -> parsed.value
                is SecurityResult.Failure -> error("synthetic sync test profile id is invalid")
            }
            profiles += profile

            val identity = LabIdentity.generate()
            val localDeviceBytes = identity.publicIdentity().deviceId()
            try {
                assertSuccess(DebugPairingIdentityStore(context).createNew(profile, identity))
                val trust = DebugTrustRepository(context, profile, localDeviceBytes)
                trust.prepare()
                trustedPeer?.let(trust::commitTrustedPeer)
                return profile to trust
            } finally {
                localDeviceBytes.fill(0)
                identity.close()
            }
        }

        fun newVault(profile: ProfileId): DebugSyntheticSyncVault =
            DebugSyntheticSyncVault(context, profile).also { vaults.add(it) }

        fun closeVault(vault: DebugSyntheticSyncVault) {
            if (vaults.contains(vault)) {
                onWorker { vault.close() }
                vaults.remove(vault)
            }
        }

        fun markerFile(profile: ProfileId, peer: DeviceId): File {
            val bytes = peer.copyBytes()
            val name = try {
                bytes.toByteString().hex() + ".bind"
            } finally {
                bytes.fill(0)
            }
            val directoryName = if (profile.value == DebugPairingIdentityStore.EMULATOR_PROFILE_NAME) {
                MARKER_DIRECTORY
            } else {
                "$MARKER_DIRECTORY-${profile.value}"
            }
            return File(File(root, directoryName), name)
        }

        fun copyMarker(fromProfile: ProfileId, toProfile: ProfileId, peer: DeviceId) {
            val source = markerFile(fromProfile, peer)
            val target = markerFile(toProfile, peer)
            val directory = checkNotNull(target.parentFile)
            if (!directory.exists()) {
                assertTrue("create isolated marker directory", directory.mkdirs())
            }
            Os.chmod(directory.path, PRIVATE_DIRECTORY_MODE)
            assertTrue("create private marker copy", target.createNewFile())
            Os.chmod(target.path, PRIVATE_FILE_MODE)
            val bytes = source.readBytes()
            try {
                target.writeBytes(bytes)
            } finally {
                bytes.fill(0)
            }
        }

        fun authorizedDeviceIds(trust: DebugTrustRepository): List<DeviceId> =
            trust.listAuthorizedPeers().map { publicIdentity ->
                deviceId(publicIdentity)
            }

        fun close() {
            var cleanupFailure: Throwable? = null
            vaults.toList().forEach { vault ->
                try {
                    onWorker { vault.close() }
                } catch (failure: Throwable) {
                    if (cleanupFailure == null) cleanupFailure = failure
                }
            }
            profiles.forEach { profile ->
                try {
                    val identityReset = DebugPairingIdentityStore(context).resetInstrumentedTestProfile(profile)
                    assertSuccess(identityReset)
                } catch (failure: Throwable) {
                    if (cleanupFailure == null) cleanupFailure = failure
                }
                try {
                    assertTrue(DebugTrustRepository.resetInstrumentedTest(context, profile))
                } catch (failure: Throwable) {
                    if (cleanupFailure == null) cleanupFailure = failure
                }
            }
            try {
                if (root.exists() && !root.deleteRecursively()) {
                    throw AssertionError("could not remove isolated synthetic sync profile data")
                }
            } catch (failure: Throwable) {
                if (cleanupFailure == null) cleanupFailure = failure
            }
            cleanupFailure?.let { throw it }
        }
    }

    private class IsolatedNoBackupContext(base: Context, private val root: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = root
    }

    private class RecordingControllerUi : DebugPairingController.Ui {
        private val statuses = LinkedBlockingQueue<PairingLabUiStatus>()

        override fun onStatus(status: PairingLabUiStatus) {
            statuses.offer(status)
        }

        override fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision> =
            CompletableFuture.completedFuture(LocalDecision.REJECT)

        fun awaitStatus(expected: PairingLabUiStatus): PairingLabUiStatus {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) error("timed out waiting for controller status $expected")
                val status = statuses.poll(remaining, TimeUnit.NANOSECONDS)
                    ?: error("timed out waiting for controller status $expected")
                if (status == expected) return status
                check(status != PairingLabUiStatus.TRUST_ERROR && status != PairingLabUiStatus.PROFILE_ERROR) {
                    "controller failed while waiting for $expected: $status"
                }
            }
        }
    }

    private fun withEnvironment(block: (TestEnvironment) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val root = File(target.cacheDir, "synthetic-sync-opt-in-${UUID.randomUUID()}")
        assertTrue("create isolated no-backup directory", root.mkdirs())
        Os.chmod(root.path, PRIVATE_DIRECTORY_MODE)
        val env = TestEnvironment(IsolatedNoBackupContext(target, root), root)
        try {
            block(env)
        } finally {
            env.close()
        }
    }

    private fun deviceId(identity: LabPublicIdentity): DeviceId {
        val bytes = identity.deviceId()
        return try {
            DeviceId(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun <T> assertSuccess(result: SecurityResult<T>): T = when (result) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> throw AssertionError("expected profile storage success, got ${result.code}")
    }

    private fun captureFailure(operation: () -> Unit): Throwable? = try {
        operation()
        null
    } catch (failure: Exception) {
        failure
    }

    private fun <T> onWorker(block: () -> T): T {
        val task = FutureTask(Callable(block))
        val worker = Thread(task, "synthetic-sync-opt-in-test").apply {
            isDaemon = true
            start()
        }
        return try {
            task.get(30, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            if (worker.isAlive) {
                worker.interrupt()
                try {
                    worker.join(5_000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    private companion object {
        const val LEDGER_DIRECTORY = "kryptopass-sync-ledgers-v1"
        const val MARKER_DIRECTORY = "kryptopass-synthetic-sync-v1"
        const val PRIVATE_DIRECTORY_MODE = 0x1c0
        const val PRIVATE_FILE_MODE = 0x180
    }
}
