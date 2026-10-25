package org.kryptopass.sync

import org.kryptopass.protocol.v1.SyncOperation
import org.kryptopass.protocol.v1.SyncRevision as WireRevision
import org.kryptopass.protocol.v1.SyncRevisionBatch as WireBatch
import okio.ByteString

/** Bounded protobuf codec for immutable revision batches. Protobuf bytes are never signed. */
object RevisionCodec {
    /** Encodes at most 32 validated revisions in one vault-bound protobuf batch. */
    fun encodeBatch(vaultId: ByteString, revisions: List<Revision>): ByteArray {
        if (vaultId.size != 16 || isZero(vaultId)) throw SyncException(SyncError.INVALID_REVISION)
        if (revisions.size > SYNC_MAX_REVISIONS_PER_BATCH) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }

        val expectedSize = encodedBatchSize(vaultId, revisions)
        val wireRevisions = try {
            ArrayList<WireRevision>(revisions.size)
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        }
        for (revision in revisions) {
            if (revision.vaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
            wireRevisions.add(
                WireRevision(
                    vault_id = revision.vaultId,
                    record_id = revision.recordId,
                    revision_id = revision.revisionId,
                    parent_revision_ids = revision.parentRevisionIds,
                    author_device_id = revision.authorDeviceId,
                    operation = when (revision.operation) {
                        Operation.WRITE -> SyncOperation.SYNC_OPERATION_WRITE
                        Operation.DELETE -> SyncOperation.SYNC_OPERATION_DELETE
                    },
                    ciphertext = revision.ciphertext,
                    content_hash = revision.contentHash,
                    signature = revision.signature,
                ),
            )
        }

        val batch = WireBatch(vault_id = vaultId, revisions = wireRevisions)
        val adapter = WireBatch.ADAPTER
        val encodedSize = try {
            adapter.encodedSize(batch)
        } catch (_: Exception) {
            throw SyncException(SyncError.ENCODE)
        }
        if (encodedSize < 0 || encodedSize > SYNC_MAX_BATCH_BYTES) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        if (encodedSize != expectedSize) throw SyncException(SyncError.ENCODE)

        val encoded = try {
            adapter.encode(batch)
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        } catch (_: Exception) {
            throw SyncException(SyncError.ENCODE)
        }
        if (encoded.size != expectedSize) throw SyncException(SyncError.ENCODE)
        return encoded
    }

    /**
     * Preflights the complete untrusted protobuf before Wire allocates repeated
     * revisions, parents, or ciphertext ByteStrings.
     */
    fun decodeBatch(bytes: ByteArray): RevisionBatch {
        if (bytes.size > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val snapshot = try {
            bytes.copyOf()
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        }
        preflightBatch(snapshot)

        val batch = try {
            WireBatch.ADAPTER.decode(snapshot)
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        } catch (_: Exception) {
            throw SyncException(SyncError.DECODE)
        }
        val vaultId = fixedBytes(batch.vault_id, 16)
        if (isZero(vaultId)) throw SyncException(SyncError.DECODE)
        if (batch.revisions.size > SYNC_MAX_REVISIONS_PER_BATCH) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }

        val revisions = try {
            ArrayList<Revision>(batch.revisions.size)
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        }
        for (wire in batch.revisions) {
            val revisionVaultId = fixedBytes(wire.vault_id, 16)
            if (isZero(revisionVaultId)) throw SyncException(SyncError.DECODE)
            if (revisionVaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
            if (wire.parent_revision_ids.size > SYNC_MAX_PARENTS ||
                wire.ciphertext.size > SYNC_MAX_CIPHERTEXT_BYTES
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val operation = when (wire.operation) {
                SyncOperation.SYNC_OPERATION_WRITE -> Operation.WRITE
                SyncOperation.SYNC_OPERATION_DELETE -> Operation.DELETE
                else -> throw SyncException(SyncError.DECODE)
            }
            val revision = try {
                Revision(
                    vaultId = vaultId,
                    recordId = fixedBytes(wire.record_id, 16),
                    revisionId = fixedBytes(wire.revision_id, 16),
                    parentRevisionIds = wire.parent_revision_ids,
                    authorDeviceId = fixedBytes(wire.author_device_id, 32),
                    operation = operation,
                    ciphertext = wire.ciphertext,
                    contentHash = fixedBytes(wire.content_hash, 32),
                    signature = fixedBytes(wire.signature, 64),
                )
            } catch (error: SyncException) {
                if (error.code == SyncError.LIMIT_EXCEEDED || error.code == SyncError.ALLOCATION) {
                    throw error
                }
                throw SyncException(SyncError.DECODE)
            } catch (_: OutOfMemoryError) {
                throw SyncException(SyncError.ALLOCATION)
            }
            revisions.add(revision)
        }
        return try {
            RevisionBatch(vaultId, revisions)
        } catch (error: SyncException) {
            if (error.code == SyncError.LIMIT_EXCEEDED || error.code == SyncError.ALLOCATION) {
                throw error
            }
            throw SyncException(SyncError.DECODE)
        }
    }

    private fun encodedBatchSize(vaultId: ByteString, revisions: List<Revision>): Int {
        var size = bytesFieldLength(vaultId.size)
        for (revision in revisions) {
            if (revision.vaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
            revision.validate()
            var revisionSize = 0
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(16)) // vault_id
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(16)) // record_id
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(16)) // revision_id
            repeat(revision.parentRevisionIds.size) {
                revisionSize = checkedAdd(revisionSize, bytesFieldLength(16))
            }
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(32)) // author_device_id
            revisionSize = checkedAdd(revisionSize, 2) // enum tag and one-byte value
            if (revision.ciphertext.size != 0) {
                revisionSize = checkedAdd(revisionSize, bytesFieldLength(revision.ciphertext.size))
            }
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(32)) // content_hash
            revisionSize = checkedAdd(revisionSize, bytesFieldLength(64)) // signature
            size = checkedAdd(size, 1 + varintLength(revisionSize) + revisionSize)
            if (size > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        return size
    }

    private fun bytesFieldLength(length: Int): Int = checkedAdd(1 + varintLength(length), length)

    private fun varintLength(value: Int): Int {
        var remaining = value
        var length = 1
        while (remaining >= 0x80) {
            remaining = remaining ushr 7
            length++
        }
        return length
    }

    private fun checkedAdd(left: Int, right: Int): Int = try {
        Math.addExact(left, right)
    } catch (_: ArithmeticException) {
        throw SyncException(SyncError.LIMIT_EXCEEDED)
    }

    private fun fixedBytes(value: ByteString, expectedSize: Int): ByteString {
        if (value.size != expectedSize) throw SyncException(SyncError.DECODE)
        return value
    }

    private fun isZero(value: ByteString): Boolean {
        for (index in 0 until value.size) if (value[index].toInt() != 0) return false
        return true
    }

    private fun isZero(value: ByteArray): Boolean {
        for (byte in value) if (byte.toInt() != 0) return false
        return true
    }

    private fun preflightBatch(bytes: ByteArray) {
        val cursor = WireCursor(bytes, 0, bytes.size)
        var revisionCount = 0
        var seenFields = 0
        while (cursor.position < cursor.end) {
            val key = readKey(cursor)
            val field = (key ushr 3).toInt()
            val wireType = (key and 0x07).toInt()
            when (field) {
                1 -> {
                    seenFields = markSingular(seenFields, 1)
                    val range = readBytesField(cursor, wireType)
                    if (range.size != 16 || allZero(bytes, range.start, range.end)) {
                        throw SyncException(SyncError.DECODE)
                    }
                }
                2 -> {
                    val range = readBytesField(cursor, wireType)
                    revisionCount++
                    if (revisionCount > SYNC_MAX_REVISIONS_PER_BATCH) {
                        throw SyncException(SyncError.LIMIT_EXCEEDED)
                    }
                    preflightRevision(bytes, range.start, range.end)
                }
                else -> skipField(cursor, wireType)
            }
        }
        if (seenFields and (1 shl 1) == 0) throw SyncException(SyncError.DECODE)
    }

    private fun preflightRevision(bytes: ByteArray, start: Int, end: Int) {
        val cursor = WireCursor(bytes, start, end)
        var parentCount = 0
        var seenFields = 0
        while (cursor.position < cursor.end) {
            val key = readKey(cursor)
            val field = (key ushr 3).toInt()
            val wireType = (key and 0x07).toInt()
            when (field) {
                1, 2, 3 -> {
                    seenFields = markSingular(seenFields, field)
                    val range = readBytesField(cursor, wireType)
                    if (range.size != 16 || allZero(bytes, range.start, range.end)) {
                        throw SyncException(SyncError.DECODE)
                    }
                }
                4 -> {
                    val range = readBytesField(cursor, wireType)
                    parentCount++
                    if (parentCount > SYNC_MAX_PARENTS) {
                        throw SyncException(SyncError.LIMIT_EXCEEDED)
                    }
                    if (range.size != 16) throw SyncException(SyncError.DECODE)
                }
                5 -> {
                    seenFields = markSingular(seenFields, 5)
                    val range = readBytesField(cursor, wireType)
                    if (range.size != 32) throw SyncException(SyncError.DECODE)
                }
                6 -> {
                    seenFields = markSingular(seenFields, 6)
                    if (wireType != 0) throw SyncException(SyncError.DECODE)
                    when (readVarint(cursor)) {
                        1L, 2L -> Unit
                        else -> throw SyncException(SyncError.DECODE)
                    }
                }
                7 -> {
                    seenFields = markSingular(seenFields, 7)
                    val range = readBytesField(cursor, wireType)
                    if (range.size > SYNC_MAX_CIPHERTEXT_BYTES) {
                        throw SyncException(SyncError.LIMIT_EXCEEDED)
                    }
                }
                8 -> {
                    seenFields = markSingular(seenFields, 8)
                    val range = readBytesField(cursor, wireType)
                    if (range.size != 32) throw SyncException(SyncError.DECODE)
                }
                9 -> {
                    seenFields = markSingular(seenFields, 9)
                    val range = readBytesField(cursor, wireType)
                    if (range.size != 64) throw SyncException(SyncError.DECODE)
                }
                else -> skipField(cursor, wireType)
            }
        }
        val requiredFields = (1 shl 1) or (1 shl 2) or (1 shl 3) or
            (1 shl 5) or (1 shl 6) or (1 shl 8) or (1 shl 9)
        if (seenFields and requiredFields != requiredFields) throw SyncException(SyncError.DECODE)
    }

    private fun readKey(cursor: WireCursor): Long {
        val key = readVarint(cursor)
        val field = key ushr 3
        if (field == 0L || field > 0x1fff_ffffL) throw SyncException(SyncError.DECODE)
        return key
    }

    private fun markSingular(seenFields: Int, field: Int): Int {
        val mask = 1 shl field
        if (seenFields and mask != 0) throw SyncException(SyncError.DECODE)
        return seenFields or mask
    }

    private fun readBytesField(cursor: WireCursor, wireType: Int): WireRange {
        if (wireType != 2) throw SyncException(SyncError.DECODE)
        val length = readVarint(cursor)
        if (length < 0L || length > Int.MAX_VALUE.toLong()) throw SyncException(SyncError.DECODE)
        val size = length.toInt()
        if (size > cursor.end - cursor.position) throw SyncException(SyncError.DECODE)
        val range = WireRange(cursor.position, cursor.position + size)
        cursor.position = range.end
        return range
    }

    private fun skipField(cursor: WireCursor, wireType: Int) {
        when (wireType) {
            0 -> readVarint(cursor)
            1 -> advance(cursor, 8)
            2 -> {
                val length = readVarint(cursor)
                if (length < 0L || length > Int.MAX_VALUE.toLong()) {
                    throw SyncException(SyncError.DECODE)
                }
                advance(cursor, length.toInt())
            }
            5 -> advance(cursor, 4)
            else -> throw SyncException(SyncError.DECODE)
        }
    }

    private fun advance(cursor: WireCursor, count: Int) {
        if (count < 0 || count > cursor.end - cursor.position) throw SyncException(SyncError.DECODE)
        cursor.position += count
    }

    private fun readVarint(cursor: WireCursor): Long {
        var value = 0L
        var shift = 0
        for (index in 0 until 10) {
            if (cursor.position >= cursor.end) throw SyncException(SyncError.DECODE)
            val byte = cursor.bytes[cursor.position++].toInt() and 0xff
            if (index == 9 && byte > 1) throw SyncException(SyncError.DECODE)
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
        }
        throw SyncException(SyncError.DECODE)
    }

    private fun allZero(bytes: ByteArray, start: Int, end: Int): Boolean {
        for (index in start until end) if (bytes[index].toInt() != 0) return false
        return true
    }

    private data class WireRange(val start: Int, val end: Int) {
        val size: Int get() = end - start
    }

    private class WireCursor(
        val bytes: ByteArray,
        var position: Int,
        val end: Int,
    )
}
