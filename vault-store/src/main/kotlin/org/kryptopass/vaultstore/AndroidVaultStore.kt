package org.kryptopass.vaultstore

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.os.Build
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.ApplyOutcome
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Batch
import org.kryptopass.sync.BatchCodec
import org.kryptopass.sync.Certificate
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.DeletionMeta
import org.kryptopass.sync.ApplyPlan
import org.kryptopass.sync.Parent
import org.kryptopass.sync.Reason
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.SetAside
import org.kryptopass.sync.Statements
import org.kryptopass.sync.StoreIndex
import org.kryptopass.sync.StoreView
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncPublicIdentity
import org.kryptopass.sync.SYNC_MAX_BATCH_BYTES
import org.kryptopass.sync.SYNC_MAX_BLOB_BYTES
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.VersionMeta
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.endorse
import org.kryptopass.sync.planApply
import org.kryptopass.vault.Recoverable
import org.kryptopass.vault.VaultException
import org.kryptopass.vault.VaultStore

/**
 * The vault on one private SQLite file in `noBackupFilesDir`: signed versions, encrypted blobs,
 * deletion marks and which records were exchanged with each peer. Beside them are the device
 * certificates that say who may write, what arrived without that proof (`set_aside`, never shown nor
 * offered) and what another device deleted lately (`recoverable`, only here).
 *
 * Only ciphertext and routing metadata are stored. Unlike Desktop there is no plaintext index: the
 * phone opens states into memory after unlocking, so a stolen file lists nothing. Blobs live in rows
 * of at most 48 KiB, which is what `CursorWindow` can return. Every method blocks and refuses the
 * main thread.
 */
class AndroidVaultStore private constructor(
    private val databaseFile: File,
    private val db: SQLiteDatabase,
) : VaultStore, AutoCloseable {
    private val monitor = Any()
    private var closed = false

    override fun index(): StoreIndex = read {
        val parents = HashMap<ByteString, MutableList<ByteString>>()
        rows("SELECT version_id, parent_id FROM version_parents") { parents.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val recipients = HashMap<ByteString, MutableList<ByteString>>()
        rows("SELECT version_id, fingerprint FROM version_recipients") { recipients.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val attachments = HashMap<ByteString, MutableList<ByteString>>()
        rows("SELECT version_id, hash FROM version_attachments") { attachments.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val versions = ArrayList<VersionMeta>()
        rows("SELECT id, record_kind, record_id, hash, content_hash, author FROM versions") {
            val id = blob(0)
            versions += VersionMeta(
                kind(getInt(1)), blob(2), id, blob(5), blob(3),
                parents[id].orEmpty().sortedWith(UNSIGNED_BYTES),
                recipients[id].orEmpty().sortedWith(UNSIGNED_BYTES),
                listOfNotNull(optionalBlob(4)) + attachments[id].orEmpty().sortedWith(UNSIGNED_BYTES),
            )
        }
        val marks = HashMap<ByteString, MutableList<ByteString>>()
        rows("SELECT record_id, fingerprint FROM deletion_recipients") { marks.getOrPut(blob(0)) { ArrayList() }.add(blob(1)) }
        val deletions = ArrayList<DeletionMeta>()
        rows("SELECT record_id, record_kind, hash, author FROM deletions") {
            val record = blob(0)
            deletions += DeletionMeta(kind(getInt(1)), record, blob(3), blob(2), marks[record].orEmpty().sortedWith(UNSIGNED_BYTES))
        }
        StoreIndex(versions, deletions)
    }

    /** Holds a consistent view of the store while an external snapshot is built. */
    fun <T> withSnapshot(block: (VaultStore) -> T): T = read {
        db.beginTransactionNonExclusive()
        try {
            block(this).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun objectCount(): Int = read { count() }

    override fun deletionCount(): Int = read {
        var count = 0
        rows("SELECT COUNT(*) FROM deletions") { count = getInt(0) }
        count
    }

    override fun version(id: ByteString): Version? = read { loadVersion(id) }

    override fun deletion(record: ByteString): Deletion? = read { loadDeletion(record) }

    override fun blob(hash: ByteString): ByteString? = read { loadBlob(hash) }

    /** Peer routing metadata is part of Desktop's full snapshot. */
    fun allSharedRecords(): List<Pair<ByteString, ByteString>> = read {
        val records = ArrayList<Pair<ByteString, ByteString>>()
        rows("SELECT peer, record_id FROM peer_records") { records += blob(0) to blob(1) }
        records
    }

    override fun sharedRecords(peer: ByteString): Set<ByteString> = read {
        val records = HashSet<ByteString>()
        rows("SELECT record_id FROM peer_records WHERE peer = ?", peer) { records += blob(0) }
        records
    }

    override fun heads(record: ByteString): List<ByteString> = read { headsOf(record) }

    override fun statements(): Statements = read {
        val certificates = ArrayList<Certificate>()
        rows(
            "SELECT device_id, signing_key, static_key, fingerprint, created_at_millis, signature " +
                "FROM device_certificates ORDER BY device_id, fingerprint",
        ) {
            certificates += Certificate(
                SyncPublicIdentity(blob(0), blob(1), blob(2)), blob(3), getLong(4), blob(5),
            )
        }
        val revocations = ArrayList<Revocation>()
        rows(
            "SELECT device_id, fingerprint, created_at_millis, signature FROM device_revocations " +
                "ORDER BY device_id, fingerprint",
        ) { revocations += Revocation(blob(0), blob(1), getLong(2), blob(3)) }
        Statements(certificates, revocations)
    }

    override fun addStatements(news: Statements) = write { insertStatements(news) }

    override fun isSetAside(hash: ByteString): Boolean = read { hasSetAside(hash) }

    override fun setAsideFrom(peer: ByteString): Int = read {
        var count = 0
        rows("SELECT COUNT(*) FROM set_aside WHERE peer = ?", peer) { count = getInt(0) }
        count
    }

    override fun apply(batch: Batch, peer: ByteString, authority: Authority): ApplyOutcome = write {
        val records = batch.deletions.map { it.recordId } + batch.versions.map { it.recordId }
        val plan = planApply(view, authority, batch, records.distinct().flatMap(::loadSetAside))
        insertSetAside(peer, plan.setAside)
        plan.exchanged.forEach { markSharedRow(peer, it) }
        carryOut(plan)
    }

    override fun reconsider(authority: Authority): ApplyOutcome = write {
        val records = ArrayList<ByteString>()
        rows("SELECT DISTINCT record_id FROM set_aside ORDER BY record_id") { records += blob(0) }
        var total = ApplyOutcome(0, 0)
        for (record in records) {
            val plan = planApply(view, authority, Batch(), loadSetAside(record))
            val done = carryOut(plan)
            total = total.copy(
                inserted = total.inserted + done.inserted,
                deletions = total.deletions + done.deletions,
                removed = total.removed + done.removed,
            )
        }
        execute("DELETE FROM recoverable WHERE deleted_at_millis < ?") { bindLong(1, oldestKept()) }
        total
    }

    override fun revokeDevice(revocation: Revocation, identity: SyncIdentity, nowMillis: Long) = write {
        val again = endorse(this, revocation, identity, nowMillis)
        again.versions.forEach(::insertVersion)
        for (mark in again.deletions) {
            execute("DELETE FROM deletions WHERE record_id = ?") { bindBlob(1, mark.recordId.toByteArray()) }
            insertDeletion(mark)
        }
        insertStatements(Statements(revocations = listOf(revocation)))
    }

    override fun recoverable(): List<Recoverable> = read {
        val found = ArrayList<Recoverable>()
        rows(
            "SELECT version_id, deleted_by, deleted_at_millis, size FROM recoverable " +
                "ORDER BY deleted_at_millis DESC, version_id",
        ) {
            if (getLong(2) < oldestKept()) return@rows
            val batch = BatchCodec.decode(readChunks("recoverable_chunks", "version_id", blob(0), getLong(3)))
            val version = batch.versions.singleOrNull() ?: throw SyncException(SyncError.INVALID_STORE)
            val content = batch.blobs.firstOrNull { blobHash(it) == version.contentHash }
                ?: throw SyncException(SyncError.INVALID_STORE)
            found += Recoverable(version, blob(1), getLong(2), content)
        }
        found
    }

    override fun forgetRecoverable(version: ByteString) = write {
        execute("DELETE FROM recoverable WHERE version_id = ?") { bindBlob(1, version.toByteArray()) }
    }

    override fun markShared(peer: ByteString, records: List<ByteString>) = write {
        records.forEach { markSharedRow(peer, it) }
    }

    override fun appendLocal(version: Version, blobs: List<ByteString>, expectedHeads: List<ByteString>) = write {
        requireHeads(version.recordId, expectedHeads)
        if (loadDeletion(version.recordId) != null) throw VaultException(VaultException.Code.NOT_FOUND)
        blobs.forEach { insertBlob(blobHash(it), it) }
        insertVersion(version)
    }

    override fun removeLocal(deletion: Deletion, expectedHeads: List<ByteString>) = write {
        requireHeads(deletion.recordId, expectedHeads)
        purge(deletion.recordId)
        insertDeletion(deletion)
        collectGarbage()
    }

    /** Populates a new isolated recovery store in one transaction; never applies to a live vault. */
    fun importRecovered(
        versions: List<Version>, deletions: List<Deletion>, blobs: Map<ByteString, ByteString>,
        shared: List<Pair<ByteString, ByteString>>, statements: Statements = Statements(), ensureActive: () -> Unit = {},
    ) = write {
        ensureActive()
        if (count() != 0) throw SyncException(SyncError.INVALID_STORE)
        val byId = versions.associateBy { it.versionId }
        if (byId.size != versions.size || deletions.map { it.recordId }.toSet().size != deletions.size) throw SyncException(SyncError.INVALID_STORE)
        val deleted = deletions.map { it.recordId }.toSet()
        if (versions.any { it.recordId in deleted }) throw SyncException(SyncError.INVALID_STORE)
        for (version in versions) {
            ensureActive()
            for (named in version.parents) {
                val parent = byId[named.versionId] ?: throw SyncException(SyncError.INVALID_STORE)
                if (parent.hash() != named.objectHash || parent.recordId != version.recordId || parent.recordKind != version.recordKind || parent.clock >= version.clock) throw SyncException(SyncError.INVALID_STORE)
            }
            for (hash in version.blobs()) if (blobs[hash] == null) throw SyncException(SyncError.INVALID_STORE)
        }
        blobs.forEach { (hash, bytes) ->
            ensureActive()
            if (bytes.size == 0 || bytes.size > SYNC_MAX_BLOB_BYTES || blobHash(bytes) != hash) throw SyncException(SyncError.INVALID_STORE)
            insertBlob(hash, bytes)
        }
        val children = HashMap<ByteString, MutableList<ByteString>>()
        val remaining = versions.associate { it.versionId to it.parents.size }.toMutableMap()
        for (version in versions) for (parent in version.parents) children.getOrPut(parent.versionId) { ArrayList() }.add(version.versionId)
        val ready = ArrayDeque<ByteString>()
        remaining.filterValues { it == 0 }.keys.forEach(ready::addLast)
        var inserted = 0
        while (ready.isNotEmpty()) {
            ensureActive()
            val id = ready.removeFirst()
            insertVersion(byId.getValue(id))
            inserted++
            for (child in children[id].orEmpty()) {
                val next = remaining.getValue(child) - 1
                remaining[child] = next
                if (next == 0) ready.addLast(child)
            }
        }
        if (inserted != versions.size) throw SyncException(SyncError.INVALID_STORE)
        deletions.forEach(::insertDeletion)
        shared.forEach { (peer, record) -> markSharedRow(peer, record) }
        insertStatements(statements)
    }

    override fun close() = synchronized(monitor) {
        if (!closed) {
            closed = true
            db.close()
        }
    }

    private val view = object : StoreView {
        override fun versionMeta(id: ByteString): Pair<ByteString, ByteString>? =
            db.rawQueryWithFactory(bind(id), "SELECT record_id, hash FROM versions WHERE id = ?", null, "").use { cursor ->
                if (cursor.moveToFirst()) cursor.getBlob(0).toByteString() to cursor.getBlob(1).toByteString() else null
            }

        override fun recipients(version: ByteString): List<ByteString> {
            val keys = ArrayList<ByteString>()
            rows("SELECT fingerprint FROM version_recipients WHERE version_id = ?", version) { keys += blob(0) }
            return keys
        }

        override fun heads(record: ByteString): List<ByteString> = headsOf(record)

        override fun deletionHash(record: ByteString): ByteString? =
            db.rawQueryWithFactory(bind(record), "SELECT hash FROM deletions WHERE record_id = ?", null, "").use { cursor ->
                if (cursor.moveToFirst()) cursor.getBlob(0).toByteString() else null
            }

        override fun hasBlob(hash: ByteString): Boolean =
            db.rawQueryWithFactory(bind(hash), "SELECT 1 FROM blobs WHERE hash = ?", null, "").use { it.moveToFirst() }
    }

    private fun requireHeads(record: ByteString, expected: List<ByteString>) {
        if (headsOf(record) != expected.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
    }

    private fun headsOf(record: ByteString): List<ByteString> {
        val heads = ArrayList<ByteString>()
        rows(
            "SELECT id FROM versions WHERE record_id = ? AND id NOT IN " +
                "(SELECT parent_id FROM version_parents)",
            record,
        ) { heads += blob(0) }
        heads.sortWith(UNSIGNED_BYTES)
        return heads
    }

    private fun count(): Int = db.rawQuery(
        "SELECT (SELECT COUNT(*) FROM versions) + (SELECT COUNT(*) FROM deletions)", null,
    ).use { cursor ->
        if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_STORE)
        cursor.getInt(0)
    }

    private fun loadVersion(id: ByteString): Version? {
        val list = { sql: String ->
            val values = ArrayList<ByteString>()
            rows(sql, id) { values += blob(0) }
            values.sortWith(UNSIGNED_BYTES)
            values
        }
        var version: Version? = null
        val parents = ArrayList<Parent>()
        rows(
            "SELECT p.parent_id, v.hash FROM version_parents p JOIN versions v ON v.id = p.parent_id " +
                "WHERE p.version_id = ?",
            id,
        ) { parents += Parent(blob(0), blob(1)) }
        parents.sortWith(compareBy(UNSIGNED_BYTES) { it.versionId })
        rows(
            "SELECT record_kind, record_id, author, clock_millis, clock_counter, state, content_hash, signature " +
                "FROM versions WHERE id = ?",
            id,
        ) {
            version = Version(
                kind(getInt(0)), blob(1), id,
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

    private fun loadDeletion(record: ByteString): Deletion? {
        val recipients = ArrayList<ByteString>()
        rows("SELECT fingerprint FROM deletion_recipients WHERE record_id = ?", record) { recipients += blob(0) }
        recipients.sortWith(UNSIGNED_BYTES)
        var deletion: Deletion? = null
        rows(
            "SELECT record_kind, author, clock_millis, clock_counter, signature FROM deletions WHERE record_id = ?",
            record,
        ) {
            deletion = Deletion(kind(getInt(0)), record, blob(1), Clock(getLong(2), getLong(3).toInt()), recipients, blob(4))
        }
        return deletion
    }

    private fun loadBlob(hash: ByteString): ByteString? {
        var size = -1L
        rows("SELECT size FROM blobs WHERE hash = ?", hash) { size = getLong(0) }
        if (size < 0) return null
        val bytes = readChunks("blob_chunks", "hash", hash, size).toByteString()
        if (blobHash(bytes) != hash) throw SyncException(SyncError.INVALID_STORE)
        return bytes
    }

    /** Bytes too large for one row, in the rows of [table] whose [column] is [owner]. */
    private fun readChunks(table: String, column: String, owner: ByteString, size: Long): ByteArray {
        if (size !in 0..SYNC_MAX_BATCH_BYTES.toLong()) throw SyncException(SyncError.INVALID_STORE)
        val out = ByteArrayOutputStream(size.toInt())
        rows("SELECT data FROM $table WHERE $column = ? ORDER BY chunk", owner) { out.write(getBlob(0)) }
        if (out.size().toLong() != size) throw SyncException(SyncError.INVALID_STORE)
        return out.toByteArray()
    }

    private fun writeChunks(table: String, column: String, owner: ByteString, bytes: ByteArray) {
        for ((chunk, offset) in (bytes.indices step CHUNK_BYTES).withIndex()) {
            db.insertOrThrow(table, null, ContentValues().apply {
                put(column, owner.toByteArray())
                put("chunk", chunk)
                put("data", bytes.copyOfRange(offset, minOf(offset + CHUNK_BYTES, bytes.size)))
            })
        }
    }

    private inline fun execute(sql: String, bind: android.database.sqlite.SQLiteStatement.() -> Unit) {
        db.compileStatement(sql).use {
            it.bind()
            it.executeUpdateDelete()
        }
    }

    /** Writes what a plan decided. */
    private fun carryOut(plan: ApplyPlan): ApplyOutcome {
        val expected = count() + plan.outcome.inserted
        for (hash in plan.released) {
            execute("DELETE FROM set_aside WHERE hash = ?") { bindBlob(1, hash.toByteArray()) }
        }
        for ((hash, reason) in plan.stillWaiting) {
            execute("UPDATE set_aside SET reason = ? WHERE hash = ?") {
                bindLong(1, reason.stored.toLong())
                bindBlob(2, hash.toByteArray())
            }
        }
        for (deletion in plan.deletions) {
            keepRecoverable(deletion)
            purge(deletion.recordId)
            insertDeletion(deletion)
        }
        plan.blobs.forEach { (hash, blob) -> insertBlob(hash, blob) }
        plan.versions.forEach(::insertVersion)
        if (plan.deletions.isNotEmpty()) collectGarbage()
        return plan.outcome.copy(removed = expected - count())
    }

    private fun insertStatements(news: Statements) {
        for (statement in news.certificates) {
            db.insertWithOnConflict("device_certificates", null, ContentValues().apply {
                put("device_id", statement.device.deviceId.toByteArray())
                put("fingerprint", statement.key.toByteArray())
                put("signing_key", statement.device.signingPublicKey.toByteArray())
                put("static_key", statement.device.staticPublicKey.toByteArray())
                put("created_at_millis", statement.createdAtMillis)
                put("signature", statement.signature.toByteArray())
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        for (statement in news.revocations) {
            db.insertWithOnConflict("device_revocations", null, ContentValues().apply {
                put("device_id", statement.device.toByteArray())
                put("fingerprint", statement.key.toByteArray())
                put("created_at_millis", statement.createdAtMillis)
                put("signature", statement.signature.toByteArray())
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    private fun hasSetAside(hash: ByteString): Boolean {
        var found = false
        rows("SELECT 1 FROM set_aside WHERE hash = ?", hash) { found = true }
        return found
    }

    private fun loadSetAside(record: ByteString): List<SetAside> {
        val found = ArrayList<SetAside>()
        rows("SELECT hash, reason, size FROM set_aside WHERE record_id = ? ORDER BY position", record) {
            found += SetAside(
                blob(0),
                BatchCodec.decode(readChunks("set_aside_chunks", "hash", blob(0), getLong(2))),
                Reason.fromStored(getInt(1)) ?: throw SyncException(SyncError.INVALID_STORE),
            )
        }
        return found
    }

    /** Keeps what [peer] brought without proof, up to a limit: past it, its oldest objects go. */
    private fun insertSetAside(peer: ByteString, objects: List<SetAside>) {
        if (objects.isEmpty()) return
        for (item in objects) {
            if (hasSetAside(item.hash)) continue
            val bytes = BatchCodec.encode(item.batch)
            db.insertOrThrow("set_aside", null, ContentValues().apply {
                put("hash", item.hash.toByteArray())
                put("record_id", item.record.toByteArray())
                put("peer", peer.toByteArray())
                put("reason", item.reason.stored)
                put("size", bytes.size)
            })
            writeChunks("set_aside_chunks", "hash", item.hash, bytes)
        }
        var count = 0
        var bytes = 0L
        val dropped = ArrayList<ByteString>()
        rows("SELECT hash, size FROM set_aside WHERE peer = ? ORDER BY position DESC", peer) {
            count++
            bytes += getLong(1)
            if (count > MAX_SET_ASIDE_OBJECTS || bytes > MAX_SET_ASIDE_BYTES) dropped += blob(0)
        }
        for (hash in dropped) {
            execute("DELETE FROM set_aside WHERE hash = ?") { bindBlob(1, hash.toByteArray()) }
        }
    }

    /**
     * Keeps an item's heads and their blobs as they are, encrypted, before another device's mark
     * deletes them. The rest of its history goes. Folders are not kept: their items stay.
     */
    private fun keepRecoverable(deletion: Deletion) {
        for (id in headsOf(deletion.recordId)) {
            val version = loadVersion(id) ?: throw SyncException(SyncError.INVALID_STORE)
            if (version.recordKind != RecordKind.ITEM) return
            val blobs = version.blobs().distinct().map { loadBlob(it) ?: throw SyncException(SyncError.INVALID_STORE) }
            val bytes = BatchCodec.encode(Batch(versions = listOf(version), blobs = blobs))
            db.insertOrThrow("recoverable", null, ContentValues().apply {
                put("version_id", id.toByteArray())
                put("deleted_by", deletion.author.toByteArray())
                put("deleted_at_millis", System.currentTimeMillis())
                put("size", bytes.size)
            })
            writeChunks("recoverable_chunks", "version_id", id, bytes)
        }
    }

    private fun oldestKept(): Long = System.currentTimeMillis() - RECOVERABLE_MILLIS

    private fun insertBlob(hash: ByteString, blob: ByteString) {
        if (view.hasBlob(hash)) return
        db.insertOrThrow("blobs", null, ContentValues().apply {
            put("hash", hash.toByteArray())
            put("size", blob.size)
        })
        writeChunks("blob_chunks", "hash", hash, blob.toByteArray())
    }

    private fun insertVersion(version: Version) {
        val id = version.versionId.toByteArray()
        db.insertOrThrow("versions", null, ContentValues().apply {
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
            db.insertOrThrow(table, null, ContentValues().apply {
                put("version_id", id)
                put(column, value.toByteArray())
            })
        }
        link("version_parents", "parent_id", version.parents.map { it.versionId })
        link("version_recipients", "fingerprint", version.recipients)
        link("version_attachments", "hash", version.attachments)
    }

    private fun insertDeletion(deletion: Deletion) {
        val record = deletion.recordId.toByteArray()
        db.insertOrThrow("deletions", null, ContentValues().apply {
            put("record_id", record)
            put("record_kind", deletion.recordKind.wire)
            put("author", deletion.author.toByteArray())
            put("clock_millis", deletion.clock.millis)
            put("clock_counter", deletion.clock.counter.toLong() and 0xffffffffL)
            put("signature", deletion.signature.toByteArray())
            put("hash", deletion.hash().toByteArray())
        })
        deletion.recipients.forEach { key ->
            db.insertOrThrow("deletion_recipients", null, ContentValues().apply {
                put("record_id", record)
                put("fingerprint", key.toByteArray())
            })
        }
    }

    private fun markSharedRow(peer: ByteString, record: ByteString) {
        db.insertWithOnConflict("peer_records", null, ContentValues().apply {
            put("peer", peer.toByteArray())
            put("record_id", record.toByteArray())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Deletes every version of a record; the schema cascades to its links. */
    private fun purge(record: ByteString) {
        db.compileStatement("DELETE FROM versions WHERE record_id = ?").use {
            it.bindBlob(1, record.toByteArray())
            it.executeUpdateDelete()
        }
    }

    private fun collectGarbage() {
        db.execSQL(
            "DELETE FROM blobs WHERE hash NOT IN (SELECT content_hash FROM versions WHERE content_hash IS NOT NULL) " +
                "AND hash NOT IN (SELECT hash FROM version_attachments)",
        )
    }

    private fun bind(vararg args: ByteString) = SQLiteDatabase.CursorFactory { _, driver, table, query ->
        args.forEachIndexed { index, value -> query.bindBlob(index + 1, value.toByteArray()) }
        android.database.sqlite.SQLiteCursor(driver, table, query)
    }

    private inline fun rows(sql: String, vararg args: ByteString, block: android.database.Cursor.() -> Unit) {
        db.rawQueryWithFactory(bind(*args), sql, null, "").use { cursor ->
            while (cursor.moveToNext()) cursor.block()
        }
    }

    private fun android.database.Cursor.blob(column: Int): ByteString = getBlob(column).toByteString()

    private fun android.database.Cursor.optionalBlob(column: Int): ByteString? =
        if (isNull(column)) null else blob(column)

    private fun kind(value: Int) = RecordKind.fromWire(value) ?: throw SyncException(SyncError.INVALID_STORE)

    private fun <T> read(block: () -> T): T = synchronized(monitor) {
        requireBackgroundThread()
        if (closed) throw SyncException(SyncError.STORAGE)
        guardedStorage { block() }
    }

    private fun <T> write(block: () -> T): T = synchronized(monitor) {
        requireBackgroundThread()
        if (closed) throw SyncException(SyncError.STORAGE)
        guardedStorage {
            db.beginTransactionNonExclusive()
            try {
                block().also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        }
    }

    companion object {
        /** Opens the vault, creating its private file if it is new. Refuses any other file. */
        fun open(context: Context): AndroidVaultStore = openDirectory(context, STORE_DIRECTORY_NAME, mustExist = false)

        /** Creates an isolated store, invisible in the picker until it is published. */
        fun createRecovered(context: Context): Pair<String, AndroidVaultStore> {
            val id = java.util.UUID.randomUUID().toString()
            val name = recoveryDirectoryName(id)
            val directory = File(canonicalNoBackupFilesDirectory(context), name)
            if (!directory.mkdir()) throw SyncException(SyncError.STORAGE)
            Os.chmod(directory.path, PRIVATE_DIR_MODE)
            return try { id to openDirectory(context, name, mustExist = false) }
            catch (failure: Exception) { directory.delete(); throw failure }
        }

        fun openRecovered(context: Context, id: String): AndroidVaultStore {
            val directory = File(canonicalNoBackupFilesDirectory(context), recoveryDirectoryName(id))
            if (!validRecoveryMarker(directory)) throw SyncException(SyncError.INVALID_STORE)
            return openDirectory(context, directory.name, mustExist = true)
        }

        fun publishRecovered(context: Context, id: String) {
            val directory = File(canonicalNoBackupFilesDirectory(context), recoveryDirectoryName(id))
            ensurePrivateDirectory(directory)
            val marker = File(directory, "ready")
            val descriptor = Os.open(marker.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW, PRIVATE_FILE_MODE)
            try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
            val parent = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
            try { Os.fsync(parent) } finally { Os.close(parent) }
        }

        /** Removes only an incomplete directory created by this importer. */
        fun discardUnpublished(context: Context, id: String) {
            val directory = File(canonicalNoBackupFilesDirectory(context), recoveryDirectoryName(id))
            if (!directory.exists() || validRecoveryMarker(directory)) return
            ensurePrivateDirectory(directory)
            val allowed = setOf(DATABASE_NAME, DATABASE_NAME + "-journal", DATABASE_NAME + "-wal", DATABASE_NAME + "-shm")
            val files = directory.listFiles() ?: return
            if (files.any { it.name !in allowed }) return
            for (file in files) {
                val stat = Os.lstat(file.path)
                if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG || stat.st_uid != android.os.Process.myUid()) return
                if (!file.delete()) return
            }
            directory.delete()
        }

        private fun validRecoveryMarker(directory: File): Boolean = try {
            val stat = Os.lstat(File(directory, "ready").path)
            stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFREG && stat.st_uid == android.os.Process.myUid() && stat.st_size == 0L && stat.st_mode and GROUP_OR_OTHER_PERMISSIONS == 0
        } catch (_: ErrnoException) { false }

        fun recovered(context: Context): List<Pair<String, Long>> {
            requireBackgroundThread()
            val root = canonicalNoBackupFilesDirectory(context)
            return root.listFiles().orEmpty().mapNotNull { directory ->
                val id = directory.name.removePrefix(RECOVERY_PREFIX)
                if (!directory.name.startsWith(RECOVERY_PREFIX) || !isRecoveryId(id)) return@mapNotNull null
                try {
                    ensurePrivateDirectory(directory)
                    val marker = File(directory, "ready")
                    if (!validRecoveryMarker(directory)) null else id to marker.lastModified()
                } catch (_: Exception) { null }
            }.sortedByDescending { it.second }
        }

        private fun isRecoveryId(id: String): Boolean = try { java.util.UUID.fromString(id).toString() == id } catch (_: IllegalArgumentException) { false }
        private fun recoveryDirectoryName(id: String): String {
            if (!isRecoveryId(id)) throw SyncException(SyncError.INVALID_STORE)
            return RECOVERY_PREFIX + id
        }

        private fun openDirectory(context: Context, name: String, mustExist: Boolean): AndroidVaultStore {
            requireBackgroundThread()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw SyncException(SyncError.STORAGE)
            val directory = File(canonicalNoBackupFilesDirectory(context), name)
            val file = File(directory, DATABASE_NAME)
            return guardedStorage {
                if (!directory.exists()) {
                    if (mustExist || !directory.mkdir()) throw SyncException(SyncError.STORAGE)
                    Os.chmod(directory.path, PRIVATE_DIR_MODE)
                }
                if (mustExist && !file.exists()) throw SyncException(SyncError.INVALID_STORE)
                ensurePrivateDirectory(directory)
                val isNew = !file.exists()
                if (isNew) {
                    val descriptor = Os.open(
                        file.path,
                        OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_EXCL or
                            OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
                        PRIVATE_FILE_MODE,
                    )
                    Os.close(descriptor)
                } else {
                    ensureDatabaseFilesSafe(file, allowJournal = true, requireDatabase = true)
                    validateHeader(file)
                }
                val database = openDatabase(file, SQLiteDatabase.OPEN_READWRITE)
                try {
                    if (isNew) database.execSQL("PRAGMA page_size=$SQLITE_PAGE_SIZE")
                    configureWritableDatabase(database)
                    if (isNew) initializeSchema(database) else checkSchema(database)
                    restrictPrivateFiles(file)
                    validateHeader(file)
                    AndroidVaultStore(file, database)
                } catch (error: Exception) {
                    database.close()
                    throw error
                }
            }
        }

        private fun initializeSchema(database: SQLiteDatabase) {
            database.execSQL("PRAGMA application_id=$DATABASE_APPLICATION_ID")
            database.execSQL("PRAGMA user_version=$DATABASE_VERSION")
            database.beginTransaction()
            try {
                SCHEMA.forEach(database::execSQL)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            // Writes the header SQLite only flushes with the first page.
            database.execSQL("VACUUM")
        }

        /** A file with an older layout is refused and left untouched. */
        private fun checkSchema(database: SQLiteDatabase) {
            val tables = HashSet<String>()
            database.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                while (cursor.moveToNext()) tables += cursor.getString(0)
            }
            if (!tables.containsAll(TABLES)) throw SyncException(SyncError.INVALID_STORE)
        }

        private const val RECOVERY_PREFIX = "kryptopass-vault-recovered-"
        private const val STORE_DIRECTORY_NAME = "kryptopass-vault-v1"
        private const val DATABASE_NAME = "vault.db"
        private const val DATABASE_APPLICATION_ID = 0x4b50_5332
        private const val DATABASE_VERSION = 1
        private const val SQLITE_PAGE_SIZE = 4096L
        private const val MAX_DATABASE_PAGES = 65_536L
        private const val MAX_DATABASE_FILE_BYTES = SQLITE_PAGE_SIZE * MAX_DATABASE_PAGES
        private const val MAX_DATABASE_STORAGE_BYTES = MAX_DATABASE_FILE_BYTES * 2
        private const val CHUNK_BYTES = 48 * 1024
        /** What one peer may have waiting here; past it, its oldest objects go. */
        private const val MAX_SET_ASIDE_OBJECTS = 1_024
        private const val MAX_SET_ASIDE_BYTES = 64L * 1024 * 1024
        private const val RECOVERABLE_MILLIS = 30L * 24 * 60 * 60 * 1000
        private val TABLES = setOf(
            "versions", "version_parents", "version_recipients", "version_attachments", "blobs", "blob_chunks",
            "deletions", "deletion_recipients", "peer_records", "device_certificates", "device_revocations",
            "set_aside", "set_aside_chunks", "recoverable", "recoverable_chunks",
        )
        private const val SQLITE_HEADER_SIZE = 100
        private const val SQLITE_FORMAT_VERSION = 1
        private const val SQLITE_RESERVED_BYTES = 0
        private const val PRIVATE_FILE_MODE = 0x180 // 0600
        private const val PRIVATE_DIR_MODE = 0x1c0 // 0700
        private const val PERMISSION_MASK = 0x1ff
        private const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        private const val OWNER_RW_PERMISSIONS = 0x180
        private val SQLITE_MAGIC = "SQLite format 3 ".toByteArray(Charsets.US_ASCII)
        private val PRESERVING_ERROR_HANDLER = DatabaseErrorHandler {
            // Throwing prevents Android's default corruption handler from deleting the file.
            throw SyncException(SyncError.INVALID_STORE)
        }
        private val SCHEMA = listOf(
            """CREATE TABLE versions (
                id BLOB PRIMARY KEY NOT NULL,
                record_kind INTEGER NOT NULL CHECK(record_kind IN (1, 2)),
                record_id BLOB NOT NULL,
                author BLOB NOT NULL,
                clock_millis INTEGER NOT NULL,
                clock_counter INTEGER NOT NULL,
                state BLOB NOT NULL,
                content_hash BLOB,
                signature BLOB NOT NULL,
                hash BLOB NOT NULL UNIQUE,
                CHECK((record_kind = 1) = (content_hash IS NOT NULL))
            )""",
            """CREATE TABLE version_parents (
                version_id BLOB NOT NULL REFERENCES versions(id) ON DELETE CASCADE,
                parent_id BLOB NOT NULL REFERENCES versions(id) ON DELETE CASCADE,
                PRIMARY KEY(version_id, parent_id)
            )""",
            """CREATE TABLE version_recipients (
                version_id BLOB NOT NULL REFERENCES versions(id) ON DELETE CASCADE,
                fingerprint BLOB NOT NULL,
                PRIMARY KEY(version_id, fingerprint)
            )""",
            """CREATE TABLE version_attachments (
                version_id BLOB NOT NULL REFERENCES versions(id) ON DELETE CASCADE,
                hash BLOB NOT NULL,
                PRIMARY KEY(version_id, hash)
            )""",
            "CREATE TABLE blobs (hash BLOB PRIMARY KEY NOT NULL, size INTEGER NOT NULL)",
            """CREATE TABLE blob_chunks (
                hash BLOB NOT NULL REFERENCES blobs(hash) ON DELETE CASCADE,
                chunk INTEGER NOT NULL,
                data BLOB NOT NULL,
                PRIMARY KEY(hash, chunk)
            )""",
            """CREATE TABLE deletions (
                record_id BLOB PRIMARY KEY NOT NULL,
                record_kind INTEGER NOT NULL CHECK(record_kind IN (1, 2)),
                author BLOB NOT NULL,
                clock_millis INTEGER NOT NULL,
                clock_counter INTEGER NOT NULL,
                signature BLOB NOT NULL,
                hash BLOB NOT NULL UNIQUE
            )""",
            """CREATE TABLE deletion_recipients (
                record_id BLOB NOT NULL REFERENCES deletions(record_id) ON DELETE CASCADE,
                fingerprint BLOB NOT NULL,
                PRIMARY KEY(record_id, fingerprint)
            )""",
            "CREATE TABLE peer_records (peer BLOB NOT NULL, record_id BLOB NOT NULL, PRIMARY KEY(peer, record_id))",
            """CREATE TABLE device_certificates (
                device_id BLOB NOT NULL,
                fingerprint BLOB NOT NULL,
                signing_key BLOB NOT NULL,
                static_key BLOB NOT NULL,
                created_at_millis INTEGER NOT NULL CHECK(created_at_millis >= 0),
                signature BLOB NOT NULL,
                PRIMARY KEY(device_id, fingerprint)
            )""",
            """CREATE TABLE device_revocations (
                device_id BLOB NOT NULL,
                fingerprint BLOB NOT NULL,
                created_at_millis INTEGER NOT NULL CHECK(created_at_millis >= 0),
                signature BLOB NOT NULL,
                PRIMARY KEY(device_id, fingerprint)
            )""",
            """CREATE TABLE set_aside (
                position INTEGER PRIMARY KEY NOT NULL,
                hash BLOB NOT NULL UNIQUE,
                record_id BLOB NOT NULL,
                peer BLOB NOT NULL,
                reason INTEGER NOT NULL CHECK(reason BETWEEN 1 AND 6),
                size INTEGER NOT NULL
            )""",
            """CREATE TABLE set_aside_chunks (
                hash BLOB NOT NULL REFERENCES set_aside(hash) ON DELETE CASCADE,
                chunk INTEGER NOT NULL,
                data BLOB NOT NULL,
                PRIMARY KEY(hash, chunk)
            )""",
            """CREATE TABLE recoverable (
                version_id BLOB PRIMARY KEY NOT NULL,
                deleted_by BLOB NOT NULL,
                deleted_at_millis INTEGER NOT NULL CHECK(deleted_at_millis >= 0),
                size INTEGER NOT NULL
            )""",
            """CREATE TABLE recoverable_chunks (
                version_id BLOB NOT NULL REFERENCES recoverable(version_id) ON DELETE CASCADE,
                chunk INTEGER NOT NULL,
                data BLOB NOT NULL,
                PRIMARY KEY(version_id, chunk)
            )""",
            "CREATE INDEX set_aside_by_record ON set_aside(record_id)",
            "CREATE INDEX versions_by_record ON versions(record_id)",
            "CREATE INDEX version_parents_by_parent ON version_parents(parent_id)",
        )

        private fun canonicalNoBackupFilesDirectory(context: Context): File {
            val frameworkRoot = context.applicationContext.noBackupFilesDir.absoluteFile
            // Keep the framework's existence check, but tolerate system aliases in its spelling.
            if (!frameworkRoot.isDirectory) throw SyncException(SyncError.STORAGE)
            val frameworkStat = Os.lstat(frameworkRoot.path)
            if (frameworkStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                frameworkStat.st_uid != android.os.Process.myUid()
            ) {
                throw SyncException(SyncError.INVALID_STORE)
            }
            val normalizedRoot = frameworkRoot.canonicalFile
            val actualRootStat = Os.lstat(normalizedRoot.path)
            if (actualRootStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                actualRootStat.st_uid != android.os.Process.myUid()
            ) {
                throw SyncException(SyncError.INVALID_STORE)
            }
            return normalizedRoot
        }

        private fun requireBackgroundThread() {
            if (Looper.myLooper() == Looper.getMainLooper()) throw SyncException(SyncError.STORAGE)
        }

        private inline fun <T> guardedStorage(block: () -> T): T = try {
            block()
        } catch (error: SyncException) {
            throw error
        } catch (error: VaultException) {
            // A stale edit is an answer for the caller, not a storage failure.
            throw error
        } catch (_: SQLiteDatabaseCorruptException) {
            throw SyncException(SyncError.INVALID_STORE)
        } catch (_: SQLiteException) {
            throw SyncException(SyncError.STORAGE)
        } catch (_: ErrnoException) {
            throw SyncException(SyncError.STORAGE)
        } catch (_: Exception) {
            throw SyncException(SyncError.STORAGE)
        }

        private fun openDatabase(file: File, flags: Int): SQLiteDatabase {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                throw SyncException(SyncError.STORAGE)
            }
            return openStrictDatabase(file, flags)
        }

        @RequiresApi(Build.VERSION_CODES.P)
        private fun openStrictDatabase(file: File, flags: Int): SQLiteDatabase = try {
            val parameters = SQLiteDatabase.OpenParams.Builder()
                .setOpenFlags(flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                .setErrorHandler(PRESERVING_ERROR_HANDLER)
                .setLookasideConfig(0, 0)
                .setJournalMode("DELETE")
                .setSynchronousMode("FULL")
                .build()
            SQLiteDatabase.openDatabase(file, parameters)
        } catch (error: SyncException) {
            throw error
        } catch (_: SQLiteDatabaseCorruptException) {
            throw SyncException(SyncError.INVALID_STORE)
        } catch (_: SQLiteException) {
            throw SyncException(SyncError.STORAGE)
        }

        private fun ensurePrivateDirectory(directory: File) {
            val absolute = directory.absoluteFile
            if (!absolute.isDirectory || absolute.canonicalFile != absolute ||
                absolute.canonicalPath != absolute.path
            ) {
                throw SyncException(SyncError.STORAGE)
            }
            val stat = Os.lstat(absolute.path)
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                stat.st_uid != android.os.Process.myUid() ||
                stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
                stat.st_mode and PERMISSION_MASK and PRIVATE_DIR_MODE != PRIVATE_DIR_MODE
            ) {
                throw SyncException(SyncError.INVALID_STORE)
            }
        }

        private fun ensureDatabaseFilesSafe(
            databaseFile: File,
            allowJournal: Boolean,
            requireDatabase: Boolean,
        ): FileIdentity {
            val parent = databaseFile.parentFile ?: throw SyncException(SyncError.STORAGE)
            ensurePrivateDirectory(parent)
            val files = listOf(
                databaseFile to MAX_DATABASE_FILE_BYTES,
                File(databaseFile.path + "-journal") to MAX_DATABASE_FILE_BYTES,
                File(databaseFile.path + "-wal") to MAX_DATABASE_FILE_BYTES,
                File(databaseFile.path + "-shm") to MAX_DATABASE_FILE_BYTES,
            )
            var combined = 0L
            var databaseIdentity: FileIdentity? = null
            var sidecarFound = false
            for ((file, maximum) in files) {
                val stat = try {
                    Os.lstat(file.path)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.ENOENT) continue
                    throw error
                }
                if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                    stat.st_uid != android.os.Process.myUid() ||
                    stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
                    stat.st_mode and PERMISSION_MASK and OWNER_RW_PERMISSIONS != OWNER_RW_PERMISSIONS ||
                    stat.st_size < 0 || stat.st_size > maximum
                ) {
                    throw SyncException(SyncError.INVALID_STORE)
                }
                if (file == databaseFile) {
                    databaseIdentity = FileIdentity(stat.st_dev, stat.st_ino)
                } else {
                    sidecarFound = true
                    if (file.name.endsWith("-wal") || file.name.endsWith("-shm") || !allowJournal) {
                        throw SyncException(SyncError.INVALID_STORE)
                    }
                }
                combined += stat.st_size
                if (combined > MAX_DATABASE_STORAGE_BYTES) {
                    throw SyncException(SyncError.LIMIT_EXCEEDED)
                }
            }
            if (requireDatabase && databaseIdentity == null || databaseIdentity == null && sidecarFound) {
                throw SyncException(SyncError.INVALID_STORE)
            }
            return databaseIdentity ?: FileIdentity(0, 0)
        }

        /** Restricts files created by SQLite after their type and owner have been checked. */
        private fun restrictPrivateFiles(databaseFile: File) {
            for (file in listOf(
                databaseFile,
                File(databaseFile.path + "-journal"),
                File(databaseFile.path + "-wal"),
                File(databaseFile.path + "-shm"),
            )) {
                val stat = try {
                    Os.lstat(file.path)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.ENOENT) continue
                    throw error
                }
                if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                    stat.st_uid != android.os.Process.myUid()
                ) {
                    throw SyncException(SyncError.INVALID_STORE)
                }
                Os.chmod(file.path, PRIVATE_FILE_MODE)
            }
        }

        private fun validateHeader(file: File) {
            val stat = Os.lstat(file.path)
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                stat.st_uid != android.os.Process.myUid() ||
                stat.st_size !in SQLITE_PAGE_SIZE..MAX_DATABASE_FILE_BYTES ||
                stat.st_size % SQLITE_PAGE_SIZE != 0L
            ) {
                throw SyncException(SyncError.INVALID_STORE)
            }
            val descriptor = Os.open(
                file.path,
                OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
                0,
            )
            val header = ByteArray(SQLITE_HEADER_SIZE)
            try {
                var offset = 0
                while (offset < header.size) {
                    val count = Os.read(descriptor, header, offset, header.size - offset)
                    if (count <= 0) throw SyncException(SyncError.INVALID_STORE)
                    offset += count
                }
                if (!header.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC) ||
                    readUnsignedShort(header, 16) != SQLITE_PAGE_SIZE.toInt() ||
                    header[18].toInt() != SQLITE_FORMAT_VERSION ||
                    header[19].toInt() != SQLITE_FORMAT_VERSION ||
                    header[20].toInt() != SQLITE_RESERVED_BYTES ||
                    readInt(header, 60) != DATABASE_VERSION ||
                    readInt(header, 68) != DATABASE_APPLICATION_ID
                ) {
                    throw SyncException(SyncError.INVALID_STORE)
                }
            } finally {
                header.fill(0)
                Os.close(descriptor)
            }
        }

        private fun configureWritableDatabase(database: SQLiteDatabase) {
            database.setForeignKeyConstraintsEnabled(true)
            val journalMode = database.rawQuery("PRAGMA journal_mode=DELETE", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.STORAGE)
                cursor.getString(0)
            }
            if (!journalMode.equals("delete", ignoreCase = true)) {
                throw SyncException(SyncError.STORAGE)
            }
            database.execSQL("PRAGMA synchronous=FULL")
            val pageSize = readPragmaLong(database, "page_size")
            if (pageSize != SQLITE_PAGE_SIZE) throw SyncException(SyncError.INVALID_STORE)
            val maximumPages = readPragmaLong(database, "max_page_count = $MAX_DATABASE_PAGES")
            if (maximumPages > MAX_DATABASE_PAGES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        }

        private fun readPragmaLong(database: SQLiteDatabase, pragma: String): Long =
            database.rawQuery("PRAGMA $pragma", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_STORE)
                cursor.getLong(0)
            }

        private fun readUnsignedShort(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        private fun readInt(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        private data class FileIdentity(val device: Long, val inode: Long)
    }
}
