package org.kryptopass.store

import android.content.ContentValues
import okio.ByteString
import org.kryptopass.sync.BatchCodec
import org.kryptopass.sync.Reason
import org.kryptopass.sync.SetAside
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** What arrived without proof of who wrote it: never shown nor offered, and with a limit for each peer. */
internal class SetAsideTable(private val rows: Rows) {
    fun has(hash: ByteString): Boolean {
        var found = false
        rows.each("SELECT 1 FROM set_aside WHERE hash = ?", hash) { found = true }
        return found
    }

    fun countFrom(peer: ByteString): Int {
        var count = 0
        rows.each("SELECT COUNT(*) FROM set_aside WHERE peer = ?", peer) { count = getInt(0) }
        return count
    }

    /** The records that have something waiting. */
    fun records(): List<ByteString> {
        val records = ArrayList<ByteString>()
        rows.each("SELECT DISTINCT record_id FROM set_aside ORDER BY record_id") { records += blob(0) }
        return records
    }

    fun of(record: ByteString): List<SetAside> {
        val found = ArrayList<SetAside>()
        rows.each("SELECT hash, reason, size FROM set_aside WHERE record_id = ? ORDER BY position", record) {
            found += SetAside(
                blob(0),
                BatchCodec.decode(rows.readChunks("set_aside_chunks", "hash", blob(0), getLong(2))),
                Reason.fromStored(getInt(1)) ?: throw SyncException(SyncError.INVALID_STORE),
            )
        }
        return found
    }

    /** Keeps what [peer] brought without proof, up to a limit: past it, its oldest objects go. */
    fun insert(peer: ByteString, objects: List<SetAside>) {
        if (objects.isEmpty()) return
        for (item in objects) {
            if (has(item.hash)) continue
            val bytes = BatchCodec.encode(item.batch)
            rows.db.insertOrThrow("set_aside", null, ContentValues().apply {
                put("hash", item.hash.toByteArray())
                put("record_id", item.record.toByteArray())
                put("peer", peer.toByteArray())
                put("reason", item.reason.stored)
                put("size", bytes.size)
            })
            rows.writeChunks("set_aside_chunks", "hash", item.hash, bytes)
        }
        var count = 0
        var bytes = 0L
        val dropped = ArrayList<ByteString>()
        rows.each("SELECT hash, size FROM set_aside WHERE peer = ? ORDER BY position DESC", peer) {
            count++
            bytes += getLong(1)
            if (count > MAX_SET_ASIDE_OBJECTS || bytes > MAX_SET_ASIDE_BYTES) dropped += blob(0)
        }
        for (hash in dropped) {
            rows.execute("DELETE FROM set_aside WHERE hash = ?") { bindBlob(1, hash.toByteArray()) }
        }
    }

    fun release(hash: ByteString) {
        rows.execute("DELETE FROM set_aside WHERE hash = ?") { bindBlob(1, hash.toByteArray()) }
    }

    fun stillWaiting(hash: ByteString, reason: Reason) {
        rows.execute("UPDATE set_aside SET reason = ? WHERE hash = ?") {
            bindLong(1, reason.stored.toLong())
            bindBlob(2, hash.toByteArray())
        }
    }

    private companion object {
        /** What one peer may have waiting here; past it, its oldest objects go. */
        const val MAX_SET_ASIDE_OBJECTS = 1_024
        const val MAX_SET_ASIDE_BYTES = 64L * 1024 * 1024
    }
}
