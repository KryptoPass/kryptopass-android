package org.kryptopass.sync

import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RevisionVectorTest {
    @Test
    fun independentPythonVectorMatchesCanonicalBytesSignatureAndObjectHash() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val author = signer.identity.publicIdentity
        val parents = fixture.getAsJsonArray("parent_revision_ids_hex")
            .map { it.asString.decodeHex().toByteString() }

        assertArrayEquals(fixture.hex("static_public_key_hex"), author.staticPublicKey.toByteArray())
        assertArrayEquals(fixture.hex("signing_public_key_hex"), author.signingPublicKey.toByteArray())
        assertArrayEquals(fixture.hex("device_id_hex"), author.deviceId.toByteArray())

        val revision = Revision.sign(
            vaultId = fixture.hex("vault_id_hex").toByteString(),
            recordId = fixture.hex("record_id_hex").toByteString(),
            revisionId = fixture.hex("revision_id_hex").toByteString(),
            parents = parents,
            operation = Operation.WRITE,
            ciphertext = fixture.hex("ciphertext_hex").toByteString(),
            identity = signer.identity,
        )

        assertEquals(fixture.hex("content_hash_hex").toByteString(), revision.contentHash)
        assertArrayEquals(fixture.hex("canonical_hex"), revision.canonicalBytes())
        assertEquals(fixture.hex("signature_hex").toByteString(), revision.signature)
        assertEquals(fixture.hex("object_hash_hex").toByteString(), revision.objectHash())
        revision.verify(author)
    }

    @Test
    fun parentOrderingUsesUnsignedByteLexicographicComparison() {
        val fixture = loadSyncFixture("sync_revision_unsigned_parent_order_v1.json")
        val signer = signerFromFixture(fixture)
        val inputParents = fixture.getAsJsonArray("parent_revision_ids_input_hex")
            .map { it.asString.decodeHex().toByteString() }
        val expectedParents = fixture.getAsJsonArray("parent_revision_ids_canonical_hex")
            .map { it.asString.decodeHex().toByteString() }

        val revision = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            fixture.hex("revision_id_hex").toByteString(),
            inputParents,
            Operation.WRITE,
            fixture.hex("ciphertext_hex").toByteString(),
            signer.identity,
        )

        assertEquals(expectedParents, revision.parentRevisionIds)
        assertArrayEquals(fixture.hex("canonical_hex"), revision.canonicalBytes())
        assertEquals(fixture.hex("signature_hex").toByteString(), revision.signature)
        assertEquals(fixture.hex("object_hash_hex").toByteString(), revision.objectHash())
    }

    @Test
    fun callerMutationCannotChangeRevisionParentsOrPreviouslyReturnedCanonicalBytes() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val parents = fixture.getAsJsonArray("parent_revision_ids_hex")
            .map { it.asString.decodeHex().toByteString() }
            .toMutableList()
        val revision = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            fixture.hex("revision_id_hex").toByteString(),
            parents,
            Operation.WRITE,
            fixture.hex("ciphertext_hex").toByteString(),
            signer.identity,
        )
        val expectedParents = revision.parentRevisionIds.toList()
        val expectedCanonical = revision.canonicalBytes()
        val expectedHash = revision.objectHash()

        parents.clear()
        parents += ByteString.of(*ByteArray(16) { 0x7f })
        val returnedCanonical = revision.canonicalBytes()
        returnedCanonical.fill(0)

        assertEquals(expectedParents, revision.parentRevisionIds)
        assertArrayEquals(expectedCanonical, revision.canonicalBytes())
        assertEquals(expectedHash, revision.objectHash())
        val exposedParents = revision.parentRevisionIds as MutableList<ByteString>
        assertTrue(runCatching { exposedParents.clear() }.isFailure)
        assertEquals(expectedParents, revision.parentRevisionIds)
        assertFalse(revision.toString().contains(fixture.get("ciphertext_hex").asString))
    }

    @Test
    fun signerOwnedMessageAndSignatureArraysCannotMutateTheSignedRevision() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val baseSigner = signerFromFixture(fixture).identity
        var messageAtCall: ByteArray? = null
        var retainedMessage: ByteArray? = null
        var retainedSignature: ByteArray? = null
        val observingSigner = object : SyncIdentity {
            override val publicIdentity: SyncPublicIdentity = baseSigner.publicIdentity

            override fun sign(message: ByteArray): ByteArray {
                messageAtCall = message.copyOf()
                retainedMessage = message
                return baseSigner.sign(message).also { retainedSignature = it }
            }
        }

        val revision = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            fixture.hex("revision_id_hex").toByteString(),
            emptyList(),
            Operation.WRITE,
            fixture.hex("ciphertext_hex").toByteString(),
            observingSigner,
        )
        val canonical = revision.canonicalBytes()
        val signature = revision.signature
        val signerMessage = checkNotNull(retainedMessage)
        val signerSignature = checkNotNull(retainedSignature)

        assertArrayEquals(canonical, checkNotNull(messageAtCall))
        assertArrayEquals(signature.toByteArray(), signerSignature)
        signerMessage.fill(0)
        signerSignature.fill(0)

        assertArrayEquals(canonical, revision.canonicalBytes())
        assertEquals(signature, revision.signature)
        revision.verify(baseSigner.publicIdentity)
    }

    @Test
    fun signerOutputMustVerifyAgainstTheDeclaredPublicIdentity() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val otherSigner = signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json"))
        val mismatchedSigner = object : SyncIdentity {
            override val publicIdentity: SyncPublicIdentity = signer.identity.publicIdentity
            override fun sign(message: ByteArray): ByteArray = otherSigner.identity.sign(message)
        }

        expectSyncError(SyncError.INVALID_SIGNATURE) {
            Revision.sign(
                fixture.hex("vault_id_hex").toByteString(),
                fixture.hex("record_id_hex").toByteString(),
                fixture.hex("revision_id_hex").toByteString(),
                emptyList(),
                Operation.WRITE,
                fixture.hex("ciphertext_hex").toByteString(),
                mismatchedSigner,
            )
        }
    }

    @Test
    fun signingKeySubstitutionCannotReuseAnotherDevicesDeviceId() {
        val signerA = signerFromFixture(loadSyncFixture("sync_revision_v1.json"))
        val signerB = signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json"))

        expectSyncError(SyncError.INVALID_SIGNATURE) {
            SyncPublicIdentity(
                deviceId = signerA.identity.publicIdentity.deviceId,
                signingPublicKey = signerB.identity.publicIdentity.signingPublicKey,
                staticPublicKey = signerB.identity.publicIdentity.staticPublicKey,
            )
        }
    }

    @Test
    fun fixtureSignatureCannotBeMovedToAnotherVaultRecordOrCiphertext() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val original = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            fixture.hex("revision_id_hex").toByteString(),
            fixture.getAsJsonArray("parent_revision_ids_hex").map {
                it.asString.decodeHex().toByteString()
            },
            Operation.WRITE,
            fixture.hex("ciphertext_hex").toByteString(),
            signer.identity,
        )

        assertTrue(runCatching { original.verify(signer.identity.publicIdentity) }.isSuccess)
        val changedVault = Revision(
            vaultId = ByteString.of(*ByteArray(16) { 0x61 }),
            recordId = original.recordId,
            revisionId = original.revisionId,
            parentRevisionIds = original.parentRevisionIds,
            authorDeviceId = original.authorDeviceId,
            operation = original.operation,
            ciphertext = original.ciphertext,
            contentHash = original.contentHash,
            signature = original.signature,
        )
        assertFalse(changedVault.objectHash() == original.objectHash())
        expectSyncError(SyncError.INVALID_SIGNATURE) {
            changedVault.verify(signer.identity.publicIdentity)
        }
        assertArrayEquals(fixture.hex("canonical_hex"), original.canonicalBytes())
    }
}
