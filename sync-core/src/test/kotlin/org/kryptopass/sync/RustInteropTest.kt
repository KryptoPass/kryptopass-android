package org.kryptopass.sync

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RustInteropTest {
    @Test
    fun rustExportIsVerifiedAndInsertedByKotlin() {
        val host = interopHost()
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val packet = parsePacket(runHost(host, "export-synthetic").also {
            assertEquals(0, it.exitCode)
        }.stdout)

        assertArrayEquals(signer.identity.publicIdentity.signingPublicKey.toByteArray(), packet.signingPublicKey)
        assertArrayEquals(signer.identity.publicIdentity.staticPublicKey.toByteArray(), packet.staticPublicKey)
        val batch = RevisionCodec.decodeBatch(packet.batchBytes)
        assertEquals(ByteArray(16) { 0x11 }.toByteString(), batch.vaultId)
        assertEquals(2, batch.revisions.size)

        val root = batch.revisions[0]
        val deletion = batch.revisions[1]
        assertEquals(ByteArray(16) { 0x22 }.toByteString(), root.recordId)
        assertEquals(ByteArray(16) { 0x33 }.toByteString(), root.revisionId)
        assertEquals(Operation.WRITE, root.operation)
        assertEquals(131_072, root.ciphertext.size)
        assertTrue(root.ciphertext.toByteArray().all { it == 0xa7.toByte() })
        assertEquals(ByteArray(16) { 0x44 }.toByteString(), deletion.revisionId)
        assertEquals(Operation.DELETE, deletion.operation)
        assertEquals(ByteString.EMPTY, deletion.ciphertext)
        assertEquals(listOf(root.revisionId), deletion.parentRevisionIds)
        batch.revisions.forEach { it.verify(signer.identity.publicIdentity) }

        val ledger = SyncLedger(
            MemoryLedgerStore(batch.vaultId),
            TrustSource { id -> signer.identity.publicIdentity.takeIf { id == it.deviceId } },
        )
        assertEquals(2, ledger.insertBatch(batch.revisions).inserted)
        assertEquals(root, ledger.get(root.revisionId))
        assertEquals(deletion, ledger.get(deletion.revisionId))
        assertEquals(listOf(deletion.revisionId), ledger.heads(root.recordId).map { it.revisionId })
    }

    @Test
    fun kotlinSyntheticGraphIsAcceptedByRust() {
        val host = interopHost()
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val vaultId = ByteArray(16) { 0x11 }.toByteString()
        val recordId = ByteArray(16) { 0x22 }.toByteString()
        val root = Revision.sign(
            vaultId,
            recordId,
            ByteArray(16) { 0x33 }.toByteString(),
            emptyList(),
            Operation.WRITE,
            ByteArray(131_072) { 0xa7.toByte() }.toByteString(),
            signer.identity,
        )
        val deletion = Revision.sign(
            vaultId,
            recordId,
            ByteArray(16) { 0x44 }.toByteString(),
            listOf(root.revisionId),
            Operation.DELETE,
            ByteString.EMPTY,
            signer.identity,
        )
        val packet = InteropPacket(
            signer.identity.publicIdentity.signingPublicKey.toByteArray(),
            signer.identity.publicIdentity.staticPublicKey.toByteArray(),
            RevisionCodec.encodeBatch(vaultId, listOf(root, deletion)),
        ).encode()

        val result = runHost(host, "accept-synthetic", packet)
        assertEquals(0, result.exitCode)
        assertEquals("ok 2\n", result.stdout.toString(Charsets.US_ASCII))
    }

    @Test
    fun rustRejectsSignatureTamperingAndSubstitutedIdentityHeader() {
        val host = interopHost()
        val fixture = loadSyncFixture("sync_revision_v1.json")
        val signer = signerFromFixture(fixture)
        val vaultId = ByteArray(16) { 0x11 }.toByteString()
        val recordId = ByteArray(16) { 0x22 }.toByteString()
        val valid = Revision.sign(
            vaultId,
            recordId,
            ByteArray(16) { 0x33 }.toByteString(),
            emptyList(),
            Operation.WRITE,
            byteArrayOf(0x01, 0x02, 0x03).toByteString(),
            signer.identity,
        )
        val wrongSignature = valid.signature.toByteArray().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val tampered = Revision(
            valid.vaultId,
            valid.recordId,
            valid.revisionId,
            valid.parentRevisionIds,
            valid.authorDeviceId,
            valid.operation,
            valid.ciphertext,
            valid.contentHash,
            wrongSignature.toByteString(),
        )
        val encoded = RevisionCodec.encodeBatch(vaultId, listOf(tampered))
        val identity = signer.identity.publicIdentity

        val signatureResult = runHost(
            host,
            "accept-synthetic",
            InteropPacket(identity.signingPublicKey.toByteArray(), identity.staticPublicKey.toByteArray(), encoded).encode(),
        )
        assertFalse(signatureResult.exitCode == 0)

        val substitutedSigningKey = identity.signingPublicKey.toByteArray().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val keyResult = runHost(
            host,
            "accept-synthetic",
            InteropPacket(substitutedSigningKey, identity.staticPublicKey.toByteArray(), RevisionCodec.encodeBatch(vaultId, listOf(valid))).encode(),
        )
        assertFalse(keyResult.exitCode == 0)
    }

    private fun interopHost(): File {
        val path = System.getenv("KP_RUST_SYNC_INTEROP_HOST")
        if (path.isNullOrBlank()) {
            if (System.getProperty("kp.sync.requireRustInterop") == "true") {
                throw AssertionError("Rust sync interop host is required for this test task")
            }
            assumeTrue("set KP_RUST_SYNC_INTEROP_HOST to enable live Rust interoperability", false)
        }
        val host = File(checkNotNull(path))
        assertTrue("Rust sync interop host must be an executable file", host.isFile && host.canExecute())
        return host
    }

    private fun runHost(host: File, mode: String, input: ByteArray? = null): HostResult {
        val process = try {
            ProcessBuilder(host.absolutePath, mode)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Exception) {
            throw AssertionError("Rust sync interop host could not be started")
        }
        if (input != null) {
            process.outputStream.use { it.write(input) }
        } else {
            process.outputStream.close()
        }

        val stdout = process.inputStream.use { it.readNBytes(MAX_PACKET_BYTES + 1) }
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("Rust sync interop host did not exit promptly")
        }
        assertTrue("Rust sync interop host exceeded the packet bound", stdout.size <= MAX_PACKET_BYTES)
        return HostResult(process.exitValue(), stdout)
    }

    private fun parsePacket(bytes: ByteArray): InteropPacket {
        require(bytes.size in HEADER_BYTES..MAX_PACKET_BYTES) { "Rust sync packet length is invalid" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)
        require(magic.contentEquals(MAGIC)) { "Rust sync packet magic is invalid" }
        val signingKey = ByteArray(PUBLIC_KEY_BYTES)
        buffer.get(signingKey)
        val staticKey = ByteArray(PUBLIC_KEY_BYTES)
        buffer.get(staticKey)
        val batchLength = buffer.int
        require(batchLength >= 0 && batchLength == buffer.remaining()) { "Rust sync packet size is invalid" }
        val batchBytes = ByteArray(batchLength)
        buffer.get(batchBytes)
        return InteropPacket(signingKey, staticKey, batchBytes)
    }

    private data class HostResult(val exitCode: Int, val stdout: ByteArray)

    private data class InteropPacket(
        val signingPublicKey: ByteArray,
        val staticPublicKey: ByteArray,
        val batchBytes: ByteArray,
    ) {
        fun encode(): ByteArray {
            require(signingPublicKey.size == PUBLIC_KEY_BYTES && staticPublicKey.size == PUBLIC_KEY_BYTES)
            require(batchBytes.size <= SYNC_MAX_BATCH_BYTES)
            return ByteBuffer.allocate(HEADER_BYTES + batchBytes.size)
                .order(ByteOrder.BIG_ENDIAN)
                .put(MAGIC)
                .put(signingPublicKey)
                .put(staticPublicKey)
                .putInt(batchBytes.size)
                .put(batchBytes)
                .array()
        }

    }

    private companion object {
        val MAGIC = "KPSI1".toByteArray(Charsets.US_ASCII)
        const val PUBLIC_KEY_BYTES = 32
        const val HEADER_BYTES = 5 + PUBLIC_KEY_BYTES + PUBLIC_KEY_BYTES + 4
        const val MAX_PACKET_BYTES = HEADER_BYTES + SYNC_MAX_BATCH_BYTES
    }
}
