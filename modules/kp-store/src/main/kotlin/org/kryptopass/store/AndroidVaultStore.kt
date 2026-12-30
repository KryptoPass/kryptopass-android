package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import okio.ByteString
import org.kryptopass.sync.ApplyOutcome
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Batch
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.ApplyPlan
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.StoreIndex
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SYNC_MAX_BLOB_BYTES
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.endorse
import org.kryptopass.sync.planApply
import org.kryptopass.core.Recoverable
import org.kryptopass.core.VaultException
import org.kryptopass.core.VaultStore

/**
 * The vault on one private SQLite file in `noBackupFilesDir`: signed versions, encrypted blobs,
 * deletion marks and which records were exchanged with each peer. Beside them are the device
 * certificates that say who may write, what arrived without that proof (`set_aside`, never shown nor
 * offered), what another device deleted lately (`recoverable`, only here) and the icons (`icons`).
 *
 * Only ciphertext and routing metadata are stored. Unlike Desktop there is no plaintext index: the
 * phone opens states into memory after unlocking, so a stolen file lists nothing. Blobs live in rows
 * of at most 48 KiB, which is what `CursorWindow` can return. Every method blocks and refuses the
 * main thread.
 */
class AndroidVaultStore
/** Only [SqliteVaultPlace.open] makes one, after looking at what the file is: nothing is checked here. */
internal constructor(
    private val db: SQLiteDatabase,
    private val copy: RevocationCopy,
) : VaultStore, AutoCloseable {
    private val monitor = Any()
    private var closed = false
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    // The tables take no turn and open no transaction: they are only used inside [read] and [write].
    private val rows = Rows(db)
    private val objects = ObjectTables(rows)
    private val statementTables = StatementTables(rows)
    private val setAside = SetAsideTable(rows)
    private val recoverables = RecoverableTable(rows, objects)
    private val shared = SharedTable(rows)
    private val icons = IconTable(rows)

    /**
     * Calls [listener] after everything that is written, from the thread that wrote it. The number of objects does not
     * tell: a deletion mark can take the place of the only version of a record.
     */
    fun addChangeListener(listener: () -> Unit) { listeners += listener }

    fun removeChangeListener(listener: () -> Unit) { listeners -= listener }

    override fun index(): StoreIndex = read { objects.index() }

    /** Holds a consistent view of the store while an external snapshot is built. */
    fun <T> withSnapshot(block: (VaultStore) -> T): T = read {
        db.beginTransactionNonExclusive()
        try {
            block(this).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun objectCount(): Int = read { objects.count() }

    override fun deletionCount(): Int = read { objects.deletionCount() }

    override fun version(id: ByteString): Version? = read { objects.version(id) }

    override fun deletion(record: ByteString): Deletion? = read { objects.deletion(record) }

    override fun blob(hash: ByteString): ByteString? = read { objects.blob(hash) }

    /** Peer routing metadata is part of Desktop's full snapshot. */
    fun allSharedRecords(): List<Pair<ByteString, ByteString>> = read { shared.all() }

    override fun sharedRecords(peer: ByteString): Set<ByteString> = read { shared.with(peer) }

    override fun heads(record: ByteString): List<ByteString> = read { objects.heads(record) }

    override fun statements(): Statements = read { statementTables.all() }

    override fun addStatements(news: Statements) = write { insertStatements(news) }

    override fun isSetAside(hash: ByteString): Boolean = read { setAside.has(hash) }

    override fun setAsideFrom(peer: ByteString): Int = read { setAside.countFrom(peer) }

    override fun apply(batch: Batch, peer: ByteString, authority: Authority): ApplyOutcome = write {
        val records = batch.deletions.map { it.recordId } + batch.versions.map { it.recordId }
        val plan = planApply(objects.view, authority, batch, records.distinct().flatMap(setAside::of))
        setAside.insert(peer, plan.setAside)
        plan.exchanged.forEach { shared.mark(peer, it) }
        carryOut(plan)
    }

    override fun reconsider(authority: Authority): ApplyOutcome = write {
        val records = setAside.records()
        var total = ApplyOutcome(0, 0)
        for (record in records) {
            val plan = planApply(objects.view, authority, Batch(), setAside.of(record))
            val done = carryOut(plan)
            total = total.copy(
                inserted = total.inserted + done.inserted,
                deletions = total.deletions + done.deletions,
                removed = total.removed + done.removed,
            )
        }
        recoverables.dropOld()
        total
    }

    override fun revokeDevice(revocation: Revocation, identity: SyncIdentity, nowMillis: Long) = write {
        val again = endorse(this, revocation, identity, nowMillis)
        again.versions.forEach(objects::insertVersion)
        for (mark in again.deletions) {
            objects.removeDeletion(mark.recordId)
            objects.insertDeletion(mark)
        }
        insertStatements(Statements(revocations = listOf(revocation)))
    }

    override fun recoverable(): List<Recoverable> = read { recoverables.all() }

    override fun forgetRecoverable(version: ByteString) = write { recoverables.forget(version) }

    override fun markShared(peer: ByteString, records: List<ByteString>) = write {
        records.forEach { shared.mark(peer, it) }
    }

    override fun appendLocal(version: Version, blobs: List<ByteString>, expectedHeads: List<ByteString>) = write {
        requireHeads(version.recordId, expectedHeads)
        if (objects.deletion(version.recordId) != null) throw VaultException(VaultException.Code.NOT_FOUND)
        blobs.forEach { objects.insertBlob(blobHash(it), it) }
        objects.insertVersion(version)
    }

    override fun removeLocal(deletion: Deletion, expectedHeads: List<ByteString>) = write {
        requireHeads(deletion.recordId, expectedHeads)
        objects.purge(deletion.recordId)
        objects.insertDeletion(deletion)
        objects.collectGarbage()
    }

    override fun join(versions: List<Version>, blobs: Map<ByteString, ByteString>, statements: Statements) = write {
        for (version in versions) {
            if (objects.deletion(version.recordId) != null) throw VaultException(VaultException.Code.STALE)
            for (named in version.parents) {
                val parent = objects.version(named.versionId) ?: throw SyncException(SyncError.MISSING_PARENT)
                if (parent.hash() != named.objectHash || parent.recordId != version.recordId || parent.recordKind != version.recordKind) {
                    throw SyncException(SyncError.MISSING_PARENT)
                }
            }
            for (hash in version.blobs()) {
                if (objects.view.hasBlob(hash)) continue
                val bytes = blobs[hash]?.takeIf { it.size in 1..SYNC_MAX_BLOB_BYTES && blobHash(it) == hash }
                    ?: throw SyncException(SyncError.MISSING_BLOB)
                objects.insertBlob(hash, bytes)
            }
            objects.insertVersion(version)
        }
        insertStatements(statements)
    }

    /** The messages with icons for [key]. */
    fun icons(key: ByteString): List<KeptIcons> = read { icons.of(key) }

    /** Those of every key, for Desktop's full snapshot. */
    fun allIcons(): List<KeptIcons> = read { icons.all() }

    /**
     * Keeps a message with icons for [key], in the place of [joined], all or nothing. Nobody is told: it changes no item.
     *
     * @return its id.
     */
    fun keepIcons(key: ByteString, message: ByteString, joined: List<ByteString> = emptyList()): ByteString = quietly {
        icons.remove(key, joined)
        icons.add(key, message)
    }

    internal val isClosed: Boolean get() = synchronized(monitor) { closed }

    /** What [VaultPlace.look] says of a vault that is open. */
    internal fun contents(): VaultFile.Present = read { VaultLayout.contents(db) }

    /** Puts in the copy all that this vault has. */
    internal fun keepRevocations() = read { copy.keep(statementTables.revocations()) }

    override fun close() = synchronized(monitor) {
        if (!closed) {
            closed = true
            db.close()
        }
    }

    private fun requireHeads(record: ByteString, expected: List<ByteString>) {
        if (objects.heads(record) != expected.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
    }

    /** Writes what a plan decided. */
    private fun carryOut(plan: ApplyPlan): ApplyOutcome {
        val expected = objects.count() + plan.outcome.inserted
        for (hash in plan.released) {
            setAside.release(hash)
        }
        for ((hash, reason) in plan.stillWaiting) {
            setAside.stillWaiting(hash, reason)
        }
        for (deletion in plan.deletions) {
            recoverables.keep(deletion)
            objects.purge(deletion.recordId)
            objects.insertDeletion(deletion)
        }
        plan.blobs.forEach { (hash, blob) -> objects.insertBlob(hash, blob) }
        plan.versions.forEach(objects::insertVersion)
        if (plan.deletions.isNotEmpty()) objects.collectGarbage()
        return plan.outcome.copy(removed = expected - objects.count())
    }

    /** The only way in for statements. */
    private fun insertStatements(news: Statements) {
        // Before the transaction is confirmed: one that is not in the copy is not kept at all.
        if (statementTables.insert(news) > 0) copy.keep(statementTables.revocations())
    }

    private fun <T> read(block: () -> T): T = synchronized(monitor) {
        requireUsable()
        VaultConnection.guarded { block() }
    }

    private fun <T> write(block: () -> T): T = quietly(block).also { listeners.forEach { it() } }

    private fun <T> quietly(block: () -> T): T = synchronized(monitor) {
        requireUsable()
        VaultConnection.guarded {
            db.beginTransactionNonExclusive()
            try {
                block().also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        }
    }

    /** With [monitor] held. */
    private fun requireUsable() {
        if (Looper.myLooper() == Looper.getMainLooper() || closed) throw SyncException(SyncError.STORAGE)
    }
}
