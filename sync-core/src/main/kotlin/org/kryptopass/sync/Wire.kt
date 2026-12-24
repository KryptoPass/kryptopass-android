package org.kryptopass.sync

import okio.ByteString
import org.kryptopass.protocol.v1.DeviceCertificate
import org.kryptopass.protocol.v1.DeviceRevocation
import org.kryptopass.protocol.v1.SyncBatch
import org.kryptopass.protocol.v1.SyncDeletion
import org.kryptopass.protocol.v1.SyncParent
import org.kryptopass.protocol.v1.SyncVersion

/** One transfer unit, in the order the receiver applies it. */
class Batch(
    val deletions: List<Deletion> = emptyList(),
    /** Parents before children. */
    val versions: List<Version> = emptyList(),
    /** Encrypted blobs the versions refer to and the receiver lacks. */
    val blobs: List<ByteString> = emptyList(),
) {
    val objects: Int get() = deletions.size + versions.size

    override fun toString(): String = "Batch(objects=$objects)"
}

/** Bounded Protocol Buffers encoding of a batch. */
object BatchCodec {
    fun encode(batch: Batch): ByteArray {
        checkCounts(batch)
        val wire = SyncBatch(
            deletions = batch.deletions.map {
                SyncDeletion(
                    record_kind = it.recordKind.wire,
                    record_id = it.recordId,
                    author = it.author,
                    clock_millis = it.clock.millis,
                    clock_counter = it.clock.counter,
                    recipients = it.recipients,
                    signature = it.signature,
                )
            },
            versions = batch.versions.map {
                SyncVersion(
                    record_kind = it.recordKind.wire,
                    record_id = it.recordId,
                    version_id = it.versionId,
                    parents = it.parents.map { parent -> SyncParent(parent.versionId, parent.objectHash) },
                    author = it.author,
                    clock_millis = it.clock.millis,
                    clock_counter = it.clock.counter,
                    recipients = it.recipients,
                    state = it.state,
                    content_hash = it.contentHash ?: ByteString.EMPTY,
                    attachments = it.attachments,
                    signature = it.signature,
                )
            },
            blobs = batch.blobs,
        )
        if (SyncBatch.ADAPTER.encodedSize(wire) > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        return try {
            wire.encode()
        } catch (_: Exception) {
            throw SyncException(SyncError.ENCODE)
        }
    }

    /** Decodes a batch and checks every object's fields; signatures and the graph are checked on apply. */
    fun decode(bytes: ByteArray): Batch {
        if (bytes.isEmpty() || bytes.size > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val wire = try {
            SyncBatch.ADAPTER.decode(bytes)
        } catch (_: Exception) {
            throw SyncException(SyncError.DECODE)
        }
        if (wire.deletions.size + wire.versions.size > SYNC_MAX_OBJECTS_PER_BATCH) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        val batch = try {
            Batch(
                deletions = wire.deletions.map {
                    Deletion(
                        kind(it.record_kind), it.record_id, it.author,
                        Clock(it.clock_millis, it.clock_counter), it.recipients, it.signature,
                    )
                },
                versions = wire.versions.map {
                    Version(
                        kind(it.record_kind), it.record_id, it.version_id,
                        it.parents.map { parent -> Parent(parent.version_id, parent.object_hash) }, it.author,
                        Clock(it.clock_millis, it.clock_counter), it.recipients, it.state,
                        it.content_hash.takeIf { hash -> hash.size != 0 }, it.attachments, it.signature,
                    )
                },
                blobs = wire.blobs,
            )
        } catch (error: SyncException) {
            throw if (error.code == SyncError.LIMIT_EXCEEDED) error else SyncException(SyncError.DECODE)
        }
        checkCounts(batch)
        return batch
    }

    private fun kind(value: Int) = RecordKind.fromWire(value) ?: throw SyncException(SyncError.DECODE)

    private fun checkCounts(batch: Batch) {
        val blobLimit = batch.versions.size * (1 + SYNC_MAX_ATTACHMENTS)
        if (batch.objects == 0 || batch.objects > SYNC_MAX_OBJECTS_PER_BATCH || batch.blobs.size > blobLimit ||
            batch.blobs.any { it.size == 0 || it.size > SYNC_MAX_BLOB_BYTES }
        ) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
    }
}

/** Protocol Buffers form of certificates and revocations. */
internal object StatementCodec {
    fun encode(certificate: Certificate) = DeviceCertificate(
        signing_public_key = certificate.device.signingPublicKey,
        static_public_key = certificate.device.staticPublicKey,
        key = certificate.key,
        created_at_millis = certificate.createdAtMillis,
        signature = certificate.signature,
    )

    fun encode(revocation: Revocation) = DeviceRevocation(
        device_id = revocation.device,
        key = revocation.key,
        created_at_millis = revocation.createdAtMillis,
        signature = revocation.signature,
    )

    /** Checks fields only; the signatures are checked against the keyring. */
    fun decode(certificates: List<DeviceCertificate>, revocations: List<DeviceRevocation>): Statements = try {
        Statements(
            certificates.map {
                Certificate(
                    certifiedIdentity(it.signing_public_key, it.static_public_key), it.key, it.created_at_millis,
                    it.signature,
                )
            },
            revocations.map { Revocation(it.device_id, it.key, it.created_at_millis, it.signature) },
        )
    } catch (_: SyncException) {
        throw SyncException(SyncError.DECODE)
    }
}
