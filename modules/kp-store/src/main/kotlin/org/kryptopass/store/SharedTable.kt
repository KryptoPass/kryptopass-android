package org.kryptopass.store

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import okio.ByteString

/** Which records were exchanged with each peer. */
internal class SharedTable(private val rows: Rows) {
    fun all(): List<Pair<ByteString, ByteString>> {
        val records = ArrayList<Pair<ByteString, ByteString>>()
        rows.each("SELECT peer, record_id FROM peer_records") { records += blob(0) to blob(1) }
        return records
    }

    fun with(peer: ByteString): Set<ByteString> {
        val records = HashSet<ByteString>()
        rows.each("SELECT record_id FROM peer_records WHERE peer = ?", peer) { records += blob(0) }
        return records
    }

    fun mark(peer: ByteString, record: ByteString) {
        rows.db.insertWithOnConflict("peer_records", null, ContentValues().apply {
            put("peer", peer.toByteArray())
            put("record_id", record.toByteArray())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }
}
