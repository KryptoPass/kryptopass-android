package org.kryptopass.store

import android.content.ContentValues
import okio.ByteString
import org.kryptopass.core.Recoverable
import org.kryptopass.sync.Batch
import org.kryptopass.sync.BatchCodec
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.blobHash

/** What another device deleted lately, only here. */
internal class RecoverableTable(private val rows: Rows, private val objects: ObjectTables) {
    fun all(): List<Recoverable> {
        val found = ArrayList<Recoverable>()
        rows.each(
            "SELECT version_id, deleted_by, deleted_at_millis, size FROM recoverable " +
                "ORDER BY deleted_at_millis DESC, version_id",
        ) {
            if (getLong(2) < oldestKept()) return@each
            val batch = BatchCodec.decode(rows.readChunks("recoverable_chunks", "version_id", blob(0), getLong(3)))
            val version = batch.versions.singleOrNull() ?: throw SyncException(SyncError.INVALID_STORE)
            val content = batch.blobs.firstOrNull { blobHash(it) == version.contentHash }
                ?: throw SyncException(SyncError.INVALID_STORE)
            found += Recoverable(version, blob(1), getLong(2), content)
        }
        return found
    }

    fun forget(version: ByteString) {
        rows.execute("DELETE FROM recoverable WHERE version_id = ?") { bindBlob(1, version.toByteArray()) }
    }

    /** What is older than the time it is kept. */
    fun dropOld() {
        rows.execute("DELETE FROM recoverable WHERE deleted_at_millis < ?") { bindLong(1, oldestKept()) }
    }

    /**
     * Keeps an item's heads and their blobs as they are, encrypted, before another device's mark
     * deletes them. The rest of its history goes. Folders are not kept: their items stay.
     */
    fun keep(deletion: Deletion) {
        for (id in objects.heads(deletion.recordId)) {
            val version = objects.version(id) ?: throw SyncException(SyncError.INVALID_STORE)
            if (version.recordKind != RecordKind.ITEM) return
            val blobs = version.blobs().distinct().map { objects.blob(it) ?: throw SyncException(SyncError.INVALID_STORE) }
            val bytes = BatchCodec.encode(Batch(versions = listOf(version), blobs = blobs))
            rows.db.insertOrThrow("recoverable", null, ContentValues().apply {
                put("version_id", id.toByteArray())
                put("deleted_by", deletion.author.toByteArray())
                put("deleted_at_millis", System.currentTimeMillis())
                put("size", bytes.size)
            })
            rows.writeChunks("recoverable_chunks", "version_id", id, bytes)
        }
    }

    private fun oldestKept(): Long = System.currentTimeMillis() - RECOVERABLE_MILLIS

    private companion object { const val RECOVERABLE_MILLIS = 30L * 24 * 60 * 60 * 1000 }
}
