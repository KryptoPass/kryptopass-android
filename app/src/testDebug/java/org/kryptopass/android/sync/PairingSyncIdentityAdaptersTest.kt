package org.kryptopass.android.sync

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LabPublicIdentity
import org.kryptopass.pairinglab.TrustRepository
import org.kryptopass.sync.Operation
import org.kryptopass.sync.Revision
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

class PairingSyncIdentityAdaptersTest {
    @Test
    fun existingPairingIdentitySignsAndVerifiesARevisionWithoutExportingKeyMaterial() = withIdentity { identity ->
        val syncIdentity = PairingSyncIdentity(identity)
        val revision = Revision.sign(
            vaultId = id(1),
            recordId = id(2),
            revisionId = id(3),
            parents = emptyList(),
            operation = Operation.WRITE,
            ciphertext = byteArrayOf(0x00, 0x80.toByte(), 0xff.toByte()).toByteString(),
            identity = syncIdentity,
        )

        revision.verify(syncIdentity.publicIdentity)
        assertEquals(syncIdentity.publicIdentity.deviceId, revision.authorDeviceId)
        assertTrue(syncIdentity.toString().contains("redacted"))
        assertTrue(!syncIdentity.toString().contains(revision.signature.toByteArray().contentToString()))
    }

    @Test
    fun unknownAndRevokedPeersStayAbsentAndLookupNeverCommitsTrust() = withIdentity { local ->
        withIdentity { unknown ->
            val repository = FakeTrustRepository(local.publicIdentity().deviceId())
            val source = PairingSyncTrustSource(PairingSyncIdentity(local).publicIdentity, repository)
            val unknownId = unknown.publicIdentity().deviceId()

            assertNull(source.lookup(unknownId.toByteString()))
            repository.add(unknown.publicIdentity())
            repository.revoke(unknownId)
            assertNull(source.lookup(unknownId.toByteString()))
            assertEquals(0, repository.commitCount)
            assertEquals(2, repository.lookupCount)
        }
    }

    @Test
    fun trustSourceRejectsWrongLocalRepositoryBindingAndSubstitutedPeerIdentity() = withIdentity { local ->
        withIdentity { wrongLocal ->
            val repositoryWithWrongLocal = FakeTrustRepository(wrongLocal.publicIdentity().deviceId())
            expectSyncError(SyncError.INVALID_LEDGER) {
                PairingSyncTrustSource(PairingSyncIdentity(local).publicIdentity, repositoryWithWrongLocal)
            }
        }

        withIdentity { requestedPeer ->
            withIdentity { substitutedPeer ->
                val repository = FakeTrustRepository(local.publicIdentity().deviceId())
                repository.bind(requestedPeer.publicIdentity(), returnedIdentity = substitutedPeer.publicIdentity())
                val source = PairingSyncTrustSource(PairingSyncIdentity(local).publicIdentity, repository)

                expectSyncError(SyncError.INVALID_SIGNATURE) {
                    source.lookup(requestedPeer.publicIdentity().deviceId().toByteString())
                }
                assertEquals(0, repository.commitCount)
            }
        }
    }

    @Test
    fun closedSignerProducesOnlyAFixedRedactedSyncError() = withIdentity { identity ->
        val syncIdentity = PairingSyncIdentity(identity)
        val publicIdHex = syncIdentity.publicIdentity.deviceId.toByteArray().joinToString("") { "%02x".format(it) }
        identity.close()

        val failure = try {
            syncIdentity.sign("synthetic message".toByteArray())
            throw AssertionError("closed identity must not sign")
        } catch (error: SyncException) {
            error
        }

        assertEquals(SyncError.INVALID_SIGNATURE, failure.code)
        assertNull(failure.cause)
        assertEquals("KryptoPass sync failure: INVALID_SIGNATURE", failure.message)
        assertTrue(failure.toString().contains("redacted"))
        assertTrue(!failure.toString().contains(publicIdHex))
        assertTrue(!failure.message.orEmpty().contains("synthetic message"))
        assertTrue(!failure.toString().contains("synthetic message"))
    }

    private fun withIdentity(block: (LabIdentity) -> Unit) {
        val identity = LabIdentity.generate()
        try {
            block(identity)
        } finally {
            identity.close()
        }
    }

    private fun id(value: Int) = ByteArray(16).also { bytes -> bytes[15] = value.toByte() }.toByteString()

    private fun expectSyncError(expected: SyncError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected SyncException($expected)")
        } catch (failure: SyncException) {
            assertEquals(expected, failure.code)
        }
    }

    private class FakeTrustRepository(localDeviceId: ByteArray) : TrustRepository {
        private val localId = localDeviceId.copyOf()
        private val peers = HashMap<String, LabPublicIdentity>()
        private val revoked = HashSet<String>()
        var lookupCount = 0
            private set
        var commitCount = 0
            private set

        override fun localDeviceId(): ByteArray = localId.copyOf()

        override fun lookupTrustedPeer(deviceId: ByteArray): LabPublicIdentity? {
            lookupCount++
            val key = key(deviceId)
            if (key in revoked) return null
            return peers[key]
        }

        override fun commitTrustedPeer(peer: LabPublicIdentity) {
            commitCount++
            peers[key(peer.deviceId())] = peer
        }

        fun add(peer: LabPublicIdentity) {
            peers[key(peer.deviceId())] = peer
        }

        fun bind(requestedIdentity: LabPublicIdentity, returnedIdentity: LabPublicIdentity) {
            peers[key(requestedIdentity.deviceId())] = returnedIdentity
        }

        fun revoke(deviceId: ByteArray) {
            revoked += key(deviceId)
        }

        private fun key(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
