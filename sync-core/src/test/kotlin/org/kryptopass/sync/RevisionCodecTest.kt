package org.kryptopass.sync

import java.security.MessageDigest
import java.util.Random
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RevisionCodecTest {
    @Test
    fun signedWriteAndDeleteRoundTripAndDeleteOmitsEmptyCiphertextWireField() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val write = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            fixture.hex("revision_id_hex").toByteString(),
            emptyList(),
            Operation.WRITE,
            fixture.hex("ciphertext_hex").toByteString(),
            signer.identity,
        )
        val tombstone = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            ByteArray(16) { 0x52 }.toByteString(),
            listOf(write.revisionId),
            Operation.DELETE,
            ByteString.EMPTY,
            signer.identity,
        )

        val encoded = RevisionCodec.encodeBatch(write.vaultId, listOf(write, tombstone))
        val decoded = RevisionCodec.decodeBatch(encoded)

        assertEquals(write.vaultId, decoded.vaultId)
        assertEquals(listOf(write, tombstone), decoded.revisions)
        decoded.revisions.forEach { it.verify(signer.identity.publicIdentity) }
        assertEquals(0, tombstone.ciphertext.size)

        val revisionWires = wireFields(encoded).filter { it.number == 2 }.map { it.payload }
        val tombstoneWire = revisionWires.single { nested ->
            wireFields(nested).single { it.number == 3 }.payload.contentEquals(tombstone.revisionId.toByteArray())
        }
        assertTrue(wireFields(tombstoneWire).none { it.number == 7 })
    }

    @Test
    fun malformedTruncatedAndInvalidWireTypesAreRejected() {
        listOf(
            byteArrayOf(0), // field number zero
            byteArrayOf(0x0a, 0xff.toByte()), // truncated length varint
            byteArrayOf(0x0a, 0x80.toByte()), // truncated length-delimited field
            byteArrayOf(0x0b, 0x0c), // protobuf group start/end
        ).forEach { malformed ->
            expectSyncError(SyncError.DECODE) { RevisionCodec.decodeBatch(malformed) }
        }
    }

    @Test
    fun duplicateSingularFieldsAndOperationValuesOutsideLiteralEnumAreRejected() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val vault = fixture.hex("vault_id_hex")
        val baseRevision = rawRevision(fixture)
        val duplicateVault = ProtoWriter()
            .bytesField(1, vault)
            .bytesField(1, ByteArray(16) { 0x62 })
            .toByteArray()
        val duplicateCiphertext = ProtoWriter()
            .raw(baseRevision)
            .bytesField(7, byteArrayOf(0x11))
            .let { rawBatch(vault, it.toByteArray()) }

        expectSyncError(SyncError.DECODE) { RevisionCodec.decodeBatch(duplicateVault) }
        expectSyncError(SyncError.DECODE) { RevisionCodec.decodeBatch(duplicateCiphertext) }

        for (value in listOf(0L, 3L, (1L shl 32) + 1L, Long.MAX_VALUE)) {
            val invalidEnumRevision = rawRevision(fixture, operation = value)
            expectSyncError(SyncError.DECODE) {
                RevisionCodec.decodeBatch(rawBatch(vault, invalidEnumRevision))
            }
        }
    }

    @Test
    fun repeatedFieldAndEncodedSizeLimitsAreEnforcedBeforeUnboundedDecode() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val vault = fixture.hex("vault_id_hex")
        val tooManyParents = rawRevision(
            fixture,
            parents = (1..17).map { ByteArray(16) { it.toByte() } },
        )
        expectSyncError(SyncError.LIMIT_EXCEEDED) {
            RevisionCodec.decodeBatch(rawBatch(vault, tooManyParents))
        }

        val oneRevision = rawRevision(fixture)
        val tooManyRevisions = ProtoWriter().bytesField(1, vault).also { batch ->
            repeat(33) { batch.bytesField(2, oneRevision) }
        }.toByteArray()
        expectSyncError(SyncError.LIMIT_EXCEEDED) { RevisionCodec.decodeBatch(tooManyRevisions) }

        val overCiphertextLimit = rawRevision(
            fixture,
            ciphertext = ByteArray(SYNC_MAX_CIPHERTEXT_BYTES + 1),
        )
        expectSyncError(SyncError.LIMIT_EXCEEDED) {
            RevisionCodec.decodeBatch(rawBatch(vault, overCiphertextLimit))
        }

        expectSyncError(SyncError.LIMIT_EXCEEDED) {
            RevisionCodec.decodeBatch(ByteArray(SYNC_MAX_BATCH_BYTES + 1))
        }
    }

    @Test
    fun exactMaximumCiphertextIsAcceptedByModelCodecAndDecoder() {
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val maxRevision = Revision.sign(
            fixture.hex("vault_id_hex").toByteString(),
            fixture.hex("record_id_hex").toByteString(),
            ByteArray(16) { 0x57 }.toByteString(),
            emptyList(),
            Operation.WRITE,
            ByteArray(SYNC_MAX_CIPHERTEXT_BYTES) { (it and 0xff).toByte() }.toByteString(),
            signer.identity,
        )

        val encoded = RevisionCodec.encodeBatch(maxRevision.vaultId, listOf(maxRevision))
        val decoded = RevisionCodec.decodeBatch(encoded)
        assertEquals(SYNC_MAX_CIPHERTEXT_BYTES, decoded.revisions.single().ciphertext.size)
        assertEquals(maxRevision, decoded.revisions.single())
    }

    @Test
    fun unknownFieldsAreSkippedWithinBatchBudget() {
        val emptyBatch = RevisionCodec.encodeBatch(ByteArray(16) { 0x4a }.toByteString(), emptyList())
        val withUnknownField = ProtoWriter().raw(emptyBatch).bytesField(127, byteArrayOf(1, 2, 3)).toByteArray()

        val decoded = RevisionCodec.decodeBatch(withUnknownField)
        assertEquals(0, decoded.revisions.size)
        assertEquals(ByteArray(16) { 0x4a }.toByteString(), decoded.vaultId)
    }

    @Test
    fun deterministicBoundedParserPropertiesHandleRandomInputsAndSingleByteMutations() {
        val random = Random(0x4b50_5359_4e43_5631L)

        repeat(128) {
            val arbitrary = ByteArray(random.nextInt(4 * 1024 + 1))
            random.nextBytes(arbitrary)
            decodeOrExpectedFailure(arbitrary)?.let(::assertDecodedBatchInvariants)
        }

        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val revision = Revision.sign(
            vaultId = fixture.hex("vault_id_hex").toByteString(),
            recordId = fixture.hex("record_id_hex").toByteString(),
            revisionId = fixture.hex("revision_id_hex").toByteString(),
            parents = fixture.getAsJsonArray("parent_revision_ids_hex").map {
                it.asString.decodeHex().toByteString()
            },
            operation = Operation.WRITE,
            ciphertext = fixture.hex("ciphertext_hex").toByteString(),
            identity = signer.identity,
        )
        val validBatch = RevisionCodec.encodeBatch(revision.vaultId, listOf(revision))
        var acceptedMutations = 0
        var rejectedMutations = 0

        repeat(128) {
            val mutated = validBatch.copyOf()
            val position = random.nextInt(mutated.size)
            val mask = random.nextInt(255) + 1
            mutated[position] = (mutated[position].toInt() xor mask).toByte()
            val decoded = decodeOrExpectedFailure(mutated)
            if (decoded == null) {
                rejectedMutations++
                return@repeat
            }

            acceptedMutations++
            assertDecodedBatchInvariants(decoded)
            decoded.revisions.forEach { candidate ->
                try {
                    candidate.verify(signer.identity.publicIdentity)
                } catch (failure: SyncException) {
                    assertEquals(SyncError.INVALID_SIGNATURE, failure.code)
                }
            }
        }

        assertTrue("fixed-seed mutations must include decodable inputs", acceptedMutations > 0)
        assertTrue("fixed-seed mutations must include parser rejections", rejectedMutations > 0)
    }

    private fun rawRevision(
        fixture: com.google.gson.JsonObject,
        operation: Long = 1L,
        parents: List<ByteArray> = emptyList(),
        ciphertext: ByteArray = fixture.hex("ciphertext_hex"),
    ): ByteArray {
        val contentHash = MessageDigest.getInstance("SHA-256").digest(ciphertext)
        return ProtoWriter()
            .bytesField(1, fixture.hex("vault_id_hex"))
            .bytesField(2, fixture.hex("record_id_hex"))
            .bytesField(3, fixture.hex("revision_id_hex"))
            .also { writer -> parents.forEach { writer.bytesField(4, it) } }
            .bytesField(5, fixture.hex("device_id_hex"))
            .varintField(6, operation)
            .also { writer -> if (ciphertext.isNotEmpty()) writer.bytesField(7, ciphertext) }
            .bytesField(8, contentHash)
            .bytesField(9, ByteArray(64))
            .toByteArray()
    }

    private fun decodeOrExpectedFailure(bytes: ByteArray): RevisionBatch? = try {
        RevisionCodec.decodeBatch(bytes)
    } catch (failure: SyncException) {
        assertTrue(
            "unexpected parser error code: ${failure.code}",
            failure.code in setOf(SyncError.DECODE, SyncError.LIMIT_EXCEEDED, SyncError.VAULT_MISMATCH),
        )
        null
    }

    private fun assertDecodedBatchInvariants(batch: RevisionBatch) {
        assertEquals(16, batch.vaultId.size)
        assertTrue(batch.revisions.size <= SYNC_MAX_REVISIONS_PER_BATCH)
        batch.revisions.forEach { revision ->
            assertEquals(batch.vaultId, revision.vaultId)
            assertTrue(revision.parentRevisionIds.size <= SYNC_MAX_PARENTS)
            assertTrue(revision.ciphertext.size <= SYNC_MAX_CIPHERTEXT_BYTES)
            val canonical = revision.canonicalBytes()
            assertFalse(canonical.isEmpty())
            assertTrue(canonical.size <= SYNC_MAX_BATCH_BYTES)
            assertArrayEquals(canonical, revision.canonicalBytes())
        }

        val encoded = RevisionCodec.encodeBatch(batch.vaultId, batch.revisions)
        assertTrue(encoded.size <= SYNC_MAX_BATCH_BYTES)
        val roundTrip = RevisionCodec.decodeBatch(encoded)
        assertEquals(batch.vaultId, roundTrip.vaultId)
        assertEquals(batch.revisions, roundTrip.revisions)
    }

    private data class WireField(val number: Int, val payload: ByteArray)

    private fun wireFields(encoded: ByteArray): List<WireField> {
        val fields = mutableListOf<WireField>()
        var offset = 0
        while (offset < encoded.size) {
            val (tag, afterTag) = readVarint(encoded, offset)
            offset = afterTag
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 7).toInt()
            require(number > 0)
            when (wireType) {
                0 -> {
                    val (value, afterValue) = readVarint(encoded, offset)
                    offset = afterValue
                    fields += WireField(number, byteArrayOf(value.toByte()))
                }
                1 -> {
                    require(encoded.size - offset >= 8)
                    fields += WireField(number, encoded.copyOfRange(offset, offset + 8))
                    offset += 8
                }
                2 -> {
                    val (length, afterLength) = readVarint(encoded, offset)
                    require(length in 0..Int.MAX_VALUE.toLong())
                    offset = afterLength
                    val end = offset + length.toInt()
                    require(end <= encoded.size)
                    fields += WireField(number, encoded.copyOfRange(offset, end))
                    offset = end
                }
                5 -> {
                    require(encoded.size - offset >= 4)
                    fields += WireField(number, encoded.copyOfRange(offset, offset + 4))
                    offset += 4
                }
                else -> error("test reader does not accept protobuf groups")
            }
        }
        return fields
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var offset = start
        while (offset < bytes.size && shift < 64) {
            val byte = bytes[offset++].toInt() and 0xff
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result to offset
            shift += 7
        }
        error("invalid test protobuf varint")
    }
}
