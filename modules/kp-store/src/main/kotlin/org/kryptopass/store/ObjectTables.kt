package org.kryptopass.store

import android.content.ContentValues
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.DeletionMeta
import org.kryptopass.sync.Parent
import org.kryptopass.sync.StoreIndex
import org.kryptopass.sync.StoreView
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.VersionMeta
import org.kryptopass.sync.blobHash

/** The versions, the deletion marks and the blobs. Only [AndroidVaultStore] calls it, with its turn and its transaction. */
internal class ObjectTables(private val rows: Rows) {
    fun index(): StoreIndex {
        val parents = HashMap<ByteString, MutableList<ByteString>>()
        rows.each("SELECT version_id, parent_id FROM version_parents") { parents.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val recipients = HashMap<ByteString, MutableList<ByteString>>()
        rows.each("SELECT version_id, fingerprint FROM version_recipients") { recipients.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val attachments = HashMap<ByteString, MutableList<ByteString>>()
        rows.each("SELECT version_id, hash FROM version_attachments") { attachments.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val versions = ArrayList<VersionMeta>()
        rows.each("SELECT id, record_kind, record_id, hash, content_hash, author FROM versions") {
            val id = blob(0)
            versions += VersionMeta(
                recordKind(getInt(1)), blob(2), id, blob(5), blob(3),
                parents[id].orEmpty().sortedWith(UNSIGNED_BYTES),
                recipients[id].orEmpty().sortedWith(UNSIGNED_BYTES),
                listOfNotNull(optionalBlob(4)) + attachments[id].orEmpty().sortedWith(UNSIGNED_BYTES),
            )
        }
        val marks = HashMap<ByteString, MutableList<ByteString>>()
        rows.each("SELECT record_id, fingerprint FROM deletion_recipients") { marks.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val deletions = ArrayList<DeletionMeta>()
        rows.each("SELECT record_id, record_kind, hash, author FROM deletions") {
            val record = blob(0)
            deletions += DeletionMeta(recordKind(getInt(1)), record, blob(3), blob(2), marks[record].orEmpty().sortedWith(UNSIGNED_BYTES))
        }
        return StoreIndex(versions, deletions)
    }

    val view = object : StoreView {
        override fun versionMeta(id: ByteString): Pair<ByteString, ByteString>? =
            rows.db.rawQueryWithFactory(rows.bind(id), "SELECT record_id, hash FROM versions WHERE id = ?", null, "").use { cursor ->
                if (cursor.moveToFirst()) cursor.getBlob(0).toByteString() to cursor.getBlob(1).toByteString() else null
            }

        override fun recipients(version: ByteString): List<ByteString> {
            val keys = ArrayList<ByteString>()
            rows.each("SELECT fingerprint FROM version_recipients WHERE version_id = ?", version) { keys += blob(0) }
            return keys
        }

        override fun heads(record: ByteString): List<ByteString> = this@ObjectTables.heads(record)

        override fun deletionHash(record: ByteString): ByteString? =
            rows.db.rawQueryWithFactory(rows.bind(record), "SELECT hash FROM deletions WHERE record_id = ?", null, "").use { cursor ->
                if (cursor.moveToFirst()) cursor.getBlob(0).toByteString() else null
            }

        override fun hasBlob(hash: ByteString): Boolean =
            rows.db.rawQueryWithFactory(rows.bind(hash), "SELECT 1 FROM blobs WHERE hash = ?", null, "").use { it.moveToFirst() }
    }

    /** Versions and deletion marks. */
    fun count(): Int = VaultLayout.objects(rows.db)

    fun deletionCount(): Int {
        var count = 0
        rows.each("SELECT COUNT(*) FROM deletions") { count = getInt(0) }
        return count
    }

    fun heads(record: ByteString): List<ByteString> {
        val heads = ArrayList<ByteString>()
        rows.each(
            "SELECT id FROM versions WHERE record_id = ? AND id NOT IN " +
                "(SELECT parent_id FROM version_parents)",
            record,
        ) { heads += blob(0) }
        heads.sortWith(UNSIGNED_BYTES)
        return heads
    }

    fun version(id: ByteString): Version? {
        val list = { sql: String ->
            val values = ArrayList<ByteString>()
            rows.each(sql, id) { values += blob(0) }
            values.sortWith(UNSIGNED_BYTES)
            values
        }
        var version: Version? = null
        val parents = ArrayList<Parent>()
        rows.each(
            "SELECT p.parent_id, v.hash FROM version_parents p JOIN versions v ON v.id = p.parent_id " +
                "WHERE p.version_id = ?",
            id,
        ) { parents += Parent(blob(0), blob(1)) }
        parents.sortWith(compareBy(UNSIGNED_BYTES) { it.versionId })
        rows.each(
            "SELECT record_kind, record_id, author, clock_millis, clock_counter, state, content_hash, signature " +
                "FROM versions WHERE id = ?",
            id,
        ) {
            version = Version(
                recordKind(getInt(0)), blob(1), id,
                parents,
                blob(2), Clock(getLong(3), getLong(4).toInt()),
                list("SELECT fingerprint FROM version_recipients WHERE version_id = ?"),
                blob(5), optionalBlob(6),
                list("SELECT hash FROM version_attachments WHERE version_id = ?"),
                blob(7),
            )
        }
        return version
    }

    fun deletion(record: ByteString): Deletion? {
        val recipients = ArrayList<ByteString>()
        rows.each("SELECT fingerprint FROM deletion_recipients WHERE record_id = ?", record) { recipients += blob(0) }
        recipients.sortWith(UNSIGNED_BYTES)
        var deletion: Deletion? = null
        rows.each(
            "SELECT record_kind, author, clock_millis, clock_counter, signature FROM deletions WHERE record_id = ?",
            record,
        ) {
            deletion = Deletion(recordKind(getInt(0)), record, blob(1), Clock(getLong(2), getLong(3).toInt()), recipients, blob(4))
        }
        return deletion
    }

    fun blob(hash: ByteString): ByteString? {
        var size = -1L
        rows.each("SELECT size FROM blobs WHERE hash = ?", hash) { size = getLong(0) }
        if (size < 0) return null
        val bytes = rows.readChunks("blob_chunks", "hash", hash, size).toByteString()
        if (blobHash(bytes) != hash) throw SyncException(SyncError.INVALID_STORE)
        return bytes
    }

    fun insertBlob(hash: ByteString, blob: ByteString) {
        if (view.hasBlob(hash)) return
        rows.db.insertOrThrow("blobs", null, ContentValues().apply {
            put("hash", hash.toByteArray())
            put("size", blob.size)
        })
        rows.writeChunks("blob_chunks", "hash", hash, blob.toByteArray())
    }

    fun insertVersion(version: Version) {
        val id = version.versionId.toByteArray()
        rows.db.insertOrThrow("versions", null, ContentValues().apply {
            put("id", id)
            put("record_kind", version.recordKind.wire)
            put("record_id", version.recordId.toByteArray())
            put("author", version.author.toByteArray())
            put("clock_millis", version.clock.millis)
            put("clock_counter", version.clock.counter.toLong() and 0xffffffffL)
            put("state", version.state.toByteArray())
            put("content_hash", version.contentHash?.toByteArray())
            put("signature", version.signature.toByteArray())
            put("hash", version.hash().toByteArray())
        })
        fun link(table: String, column: String, values: List<ByteString>) = values.forEach { value ->
            rows.db.insertOrThrow(table, null, ContentValues().apply {
                put("version_id", id)
                put(column, value.toByteArray())
            })
        }
        link("version_parents", "parent_id", version.parents.map { it.versionId })
        link("version_recipients", "fingerprint", version.recipients)
        link("version_attachments", "hash", version.attachments)
    }

    fun insertDeletion(deletion: Deletion) {
        val record = deletion.recordId.toByteArray()
        rows.db.insertOrThrow("deletions", null, ContentValues().apply {
            put("record_id", record)
            put("record_kind", deletion.recordKind.wire)
            put("author", deletion.author.toByteArray())
            put("clock_millis", deletion.clock.millis)
            put("clock_counter", deletion.clock.counter.toLong() and 0xffffffffL)
            put("signature", deletion.signature.toByteArray())
            put("hash", deletion.hash().toByteArray())
        })
        deletion.recipients.forEach { key ->
            rows.db.insertOrThrow("deletion_recipients", null, ContentValues().apply {
                put("record_id", record)
                put("fingerprint", key.toByteArray())
            })
        }
    }

    fun removeDeletion(record: ByteString) {
        rows.execute("DELETE FROM deletions WHERE record_id = ?") { bindBlob(1, record.toByteArray()) }
    }

    /** Deletes every version of a record; the schema cascades to its links. */
    fun purge(record: ByteString) {
        rows.db.compileStatement("DELETE FROM versions WHERE record_id = ?").use {
            it.bindBlob(1, record.toByteArray())
            it.executeUpdateDelete()
        }
    }

    fun collectGarbage() {
        rows.db.execSQL(
            "DELETE FROM blobs WHERE hash NOT IN (SELECT content_hash FROM versions WHERE content_hash IS NOT NULL) " +
                "AND hash NOT IN (SELECT hash FROM version_attachments)",
        )
    }
}
