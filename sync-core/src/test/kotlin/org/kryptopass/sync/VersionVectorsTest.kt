package org.kryptopass.sync

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The same objects as Desktop's `version_vectors.rs` must produce the same bytes. */
class VersionVectorsTest {
    private val vectors: JsonObject = JsonParser.parseString(
        File(checkNotNull(System.getProperty("kp.sync.fixtureDir")), "versions-v1.json").readText(),
    ).asJsonObject
    private val author = TestIdentity(0x11, 0x22)

    private fun digest(text: String) = blobHash(text.toByteArray().bytes())

    private fun item() = Version.sign(
        RecordKind.ITEM, filled(16, 0xa1), filled(16, 0xb2),
        listOf(Parent(filled(16, 0xc4), filled(32, 0xd4)), Parent(filled(16, 0xc3), filled(32, 0xd3))),
        Clock(1_790_000_000_123, 7), listOf(filled(20, 0xe2), filled(20, 0xe1)),
        "sealed state".toByteArray().bytes(), digest("sealed content"),
        listOf(digest("second"), digest("first")), author,
    )

    private fun folder() = Version.sign(
        RecordKind.FOLDER, filled(16, 0xa5), filled(16, 0xb6), emptyList(), Clock(-1L, -1),
        listOf(filled(32, 0xee)), "sealed folder".toByteArray().bytes(), null, emptyList(), author,
    )

    private fun deletion() = Deletion.sign(
        RecordKind.ITEM, filled(16, 0xa7), Clock(1_790_000_000_999, 0),
        listOf(filled(20, 0xe2), filled(20, 0xe1)), author,
    )

    private fun check(name: String, canonical: ByteArray, signature: ByteString, hash: ByteString) {
        val expected = vectors.getAsJsonObject(name)
        assertEquals(name, expected["canonical"].asString, canonical.bytes().hex())
        assertEquals(name, expected["signature"].asString, signature.hex())
        assertEquals(name, expected["hash"].asString, hash.hex())
    }

    @Test
    fun theDeviceIdentityMatchesDesktop() {
        val expected = vectors.getAsJsonObject("author")
        assertEquals(expected["device_id"].asString, author.publicIdentity.deviceId.hex())
        assertEquals(expected["signing_public_key"].asString, author.publicIdentity.signingPublicKey.hex())
        assertEquals(expected["static_public_key"].asString, author.publicIdentity.staticPublicKey.hex())
    }

    @Test
    fun signedObjectsMatchDesktopByteForByte() {
        item().let { check("item", it.canonicalBytes(), it.signature, it.hash()) }
        folder().let { check("folder", it.canonicalBytes(), it.signature, it.hash()) }
        deletion().let { check("deletion", it.canonicalBytes(), it.signature, it.hash()) }
    }

    @Test
    fun whatAKeySignsMatchesDesktopByteForByte() {
        val device = author.publicIdentity
        val key = filled(20, 0xe1)
        assertEquals(
            vectors["certificate"].asString,
            Certificate.message(device, key, 1_790_000_000_123).bytes().hex(),
        )
        assertEquals(
            vectors["revocation"].asString,
            Revocation.message(device.deviceId, key, 1_790_000_000_456).bytes().hex(),
        )
    }

    @Test
    fun aBatchFromDesktopDecodesVerifiesAndReencodesIdentically() {
        val wire = vectors["batch"].asString
        val batch = BatchCodec.decode(wire.decodeHex().toByteArray())
        assertEquals(1, batch.deletions.size)
        assertEquals(2, batch.versions.size)
        batch.versions.forEach { it.verify(author.publicIdentity) }
        batch.deletions.forEach { it.verify(author.publicIdentity) }
        assertEquals(item().hash(), batch.versions[0].hash())
        assertEquals(wire, BatchCodec.encode(batch).bytes().hex())
    }

    @Test
    fun anyChangeBreaksTheSignature() {
        val version = item()
        val tampered = Version(
            version.recordKind, version.recordId, version.versionId, version.parents, version.author,
            Clock(version.clock.millis + 1, version.clock.counter), version.recipients, version.state,
            version.contentHash, version.attachments, version.signature,
        )
        val failure = assertThrows(SyncException::class.java) { tampered.verify(author.publicIdentity) }
        assertEquals(SyncError.INVALID_SIGNATURE, failure.code)
        assertThrows(SyncException::class.java) { version.verify(TestIdentity(1, 2).publicIdentity) }
    }

    @Test
    fun objectsMustMatchTheirKindAndOrder() {
        val valid = item()
        fun build(kind: RecordKind = valid.recordKind, parents: List<Parent> = valid.parents, hash: ByteString? = valid.contentHash) =
            Version(kind, valid.recordId, valid.versionId, parents, valid.author, valid.clock, valid.recipients, valid.state, hash, valid.attachments, valid.signature)
        assertThrows(SyncException::class.java) { build(hash = null) }
        assertThrows(SyncException::class.java) { build(kind = RecordKind.FOLDER) }
        assertThrows(SyncException::class.java) { build(parents = valid.parents.reversed()) }
        assertThrows(SyncException::class.java) { build(parents = listOf(valid.asParent())) }
        assertArrayEquals(valid.canonicalBytes(), build().canonicalBytes())
    }

    @Test
    fun hostileBatchesAreRefused() {
        assertThrows(SyncException::class.java) { BatchCodec.decode(ByteArray(0)) }
        assertThrows(SyncException::class.java) { BatchCodec.decode(ByteArray(32) { -1 }) }
        assertThrows(SyncException::class.java) { BatchCodec.decode(ByteArray(SYNC_MAX_BATCH_BYTES + 1)) }
        assertThrows(SyncException::class.java) { BatchCodec.encode(Batch()) }
    }

    @Test
    fun theClockAlwaysMovesPastItsParents() {
        assertEquals(Clock(100, 0), Clock.next(100, emptyList()))
        assertEquals(Clock(100, 0), Clock.next(100, listOf(Clock(99, 5))))
        assertEquals(Clock(200, 6), Clock.next(100, listOf(Clock(200, 5), Clock(50, 9))))
    }
}
