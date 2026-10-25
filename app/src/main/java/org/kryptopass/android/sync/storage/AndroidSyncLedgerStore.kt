package org.kryptopass.android.sync.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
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
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.LedgerStore
import org.kryptopass.sync.LedgerTransaction
import org.kryptopass.sync.Operation
import org.kryptopass.sync.Revision
import org.kryptopass.sync.RevisionMetadata
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import java.io.File
import java.util.Collections
import java.util.Locale

/**
 * Isolated Android SQLite store for opaque signed revision objects.
 *
 * The database lives in a dedicated private child of `noBackupFilesDir`, uses a schema unrelated
 * to the active vault, and stores ciphertext in rows no larger than 48 KiB. All methods perform
 * synchronous SQLite I/O and therefore require a worker thread. Creation and opening are explicit.
 */
class AndroidSyncLedgerStore private constructor(
    private val databaseFile: File,
    private val namespace: String,
    override val vaultId: ByteString,
    private val database: SQLiteDatabase,
) : LedgerStore {
    private val monitor = Any()
    private var closed = false
    private var transactionActive = false

    override fun changeCount(): Int = synchronized(monitor) {
        requireBackgroundThread()
        ensureOpen()
        if (transactionActive) throw SyncException(SyncError.STORAGE)
        guardedStorage {
            ensureDatabaseFilesSafe(databaseFile, allowJournal = true, requireDatabase = true)
            validateHeader(databaseFile)
            validatePageBounds(database)
            database.rawQuery("SELECT COUNT(*) FROM revisions", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                val count = cursor.getLong(0)
                if (count !in 0..MAX_LEDGER_REVISIONS.toLong()) {
                    throw SyncException(SyncError.LIMIT_EXCEEDED)
                }
                count.toInt()
            }
        }
    }

    override fun <T> transaction(block: (LedgerTransaction) -> T): T = synchronized(monitor) {
        requireBackgroundThread()
        ensureOpen()
        if (transactionActive) throw SyncException(SyncError.STORAGE)
        transactionActive = true
        try {
            guardedStorage {
                ensureDatabaseFilesSafe(databaseFile, allowJournal = true, requireDatabase = true)
                validateHeader(databaseFile)
                database.beginTransaction()
                var active = true
                try {
                    val transaction = AndroidTransaction(database, Thread.currentThread()) { active && !closed }
                    val result = block(transaction)
                    ensureOpen()
                    transaction.validateStoreBounds()
                    restrictPrivateFiles(databaseFile)
                    ensureDatabaseFilesSafe(databaseFile, allowJournal = true, requireDatabase = true)
                    validatePageBounds(database)
                    database.setTransactionSuccessful()
                    result
                } finally {
                    active = false
                    database.endTransaction()
                }
            }
        } finally {
            transactionActive = false
        }
    }

    override fun close() = synchronized(monitor) {
        requireBackgroundThread()
        if (transactionActive) throw SyncException(SyncError.STORAGE)
        if (!closed) {
            closed = true
            try {
                database.close()
            } catch (_: Exception) {
                throw SyncException(SyncError.STORAGE)
            }
        }
    }

    private fun ensureOpen() {
        if (closed || !database.isOpen) throw SyncException(SyncError.STORAGE)
    }

    private inner class AndroidTransaction(
        private val db: SQLiteDatabase,
        private val owner: Thread,
        private val active: () -> Boolean,
    ) : LedgerTransaction {
        override fun index(): List<RevisionMetadata> {
            ensureActive()
            val parentsByChild = HashMap<ByteString, MutableList<ByteString>>()
            var edgeCount = 0
            db.rawQuery(
                "SELECT child_id, parent_id FROM parent_edges ORDER BY child_id, parent_id " +
                    "LIMIT ${MAX_LEDGER_EDGES + 1}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    edgeCount++
                    if (edgeCount > MAX_LEDGER_EDGES) throw SyncException(SyncError.LIMIT_EXCEEDED)
                    val childId = readFixedBlob(cursor, 0, 16)
                    val parentId = readFixedBlob(cursor, 1, 16)
                    val parents = parentsByChild.getOrPut(childId) { ArrayList() }
                    parents += parentId
                    if (parents.size > MAX_PARENTS) throw SyncException(SyncError.LIMIT_EXCEEDED)
                }
            }

            val metadata = ArrayList<RevisionMetadata>()
            db.rawQuery(
                "SELECT revision_id, record_id, revision_hash, ciphertext_length, " +
                    "typeof(revision_id), typeof(record_id), typeof(revision_hash), " +
                    "typeof(ciphertext_length) FROM revisions ORDER BY revision_id " +
                    "LIMIT ${MAX_LEDGER_REVISIONS + 1}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    if (metadata.size >= MAX_LEDGER_REVISIONS) {
                        throw SyncException(SyncError.LIMIT_EXCEEDED)
                    }
                    if (cursor.getString(4) != "blob" || cursor.getString(5) != "blob" ||
                        cursor.getString(6) != "blob" || cursor.getString(7) != "integer"
                    ) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                    val revisionId = readFixedBlob(cursor, 0, 16)
                    val recordId = readFixedBlob(cursor, 1, 16)
                    val revisionHash = readFixedBlob(cursor, 2, 32)
                    val ciphertextLength = cursor.getLong(3)
                    if (ciphertextLength !in 0..MAX_CIPHERTEXT_BYTES.toLong()) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                    val parents = parentsByChild.remove(revisionId).orEmpty()
                    metadata += RevisionMetadata(
                        recordId,
                        revisionId,
                        revisionHash,
                        parents,
                        ciphertextLength.toInt(),
                    )
                }
            }
            if (parentsByChild.isNotEmpty()) throw SyncException(SyncError.INVALID_LEDGER)
            validateAggregate()
            return Collections.unmodifiableList(metadata)
        }

        override fun get(revisionId: ByteString): Revision? {
            ensureActive()
            if (revisionId.size != 16 || revisionId.toByteArray().all { it == 0.toByte() }) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
            val row = db.rawQuery(
                "SELECT record_id, author_device_id, operation, ciphertext_length, content_hash, " +
                    "signature, revision_hash, typeof(record_id), typeof(author_device_id), " +
                    "typeof(operation), typeof(ciphertext_length), typeof(content_hash), " +
                    "typeof(signature), typeof(revision_hash) FROM revisions " +
                    "WHERE revision_id = ${blobLiteral(revisionId)}",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                if (cursor.getString(7) != "blob" || cursor.getString(8) != "blob" ||
                    cursor.getString(9) != "integer" || cursor.getString(10) != "integer" ||
                    cursor.getString(11) != "blob" || cursor.getString(12) != "blob" ||
                    cursor.getString(13) != "blob"
                ) {
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                val operation = cursor.getLong(2)
                val ciphertextLength = cursor.getLong(3)
                if (operation !in 1L..2L ||
                    ciphertextLength !in 0..MAX_CIPHERTEXT_BYTES.toLong() ||
                    (operation == 1L && ciphertextLength == 0L) ||
                    (operation == 2L && ciphertextLength != 0L)
                ) {
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                RevisionRow(
                    recordId = readFixedBlob(cursor, 0, 16),
                    authorDeviceId = readFixedBlob(cursor, 1, 32),
                    operation = operation.toInt(),
                    ciphertextLength = ciphertextLength.toInt(),
                    contentHash = readFixedBlob(cursor, 4, 32),
                    signature = readFixedBlob(cursor, 5, 64),
                    revisionHash = readFixedBlob(cursor, 6, 32),
                )
            }
            val parents = readParents(revisionId)
            val ciphertext = readCiphertext(revisionId, row.ciphertextLength)
            val revision = try {
                Revision(
                    vaultId = vaultId,
                    recordId = row.recordId,
                    revisionId = revisionId,
                    parentRevisionIds = parents,
                    authorDeviceId = row.authorDeviceId,
                    operation = if (row.operation == 1) Operation.WRITE else Operation.DELETE,
                    ciphertext = ciphertext.toByteString(),
                    contentHash = row.contentHash,
                    signature = row.signature,
                )
            } finally {
                ciphertext.fill(0)
            }
            if (revision.objectHash() != row.revisionHash) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            return revision
        }

        override fun insert(revision: Revision) {
            ensureActive()
            if (revision.vaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
            if (revision.revisionId.size != 16 || revision.recordId.size != 16 ||
                revision.authorDeviceId.size != 32 || revision.contentHash.size != 32 ||
                revision.signature.size != 64 || revision.parentRevisionIds.size > MAX_PARENTS
            ) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
            if (revision.ciphertext.size !in 0..MAX_CIPHERTEXT_BYTES ||
                (revision.operation == Operation.WRITE && revision.ciphertext.size == 0) ||
                (revision.operation == Operation.DELETE && revision.ciphertext.size != 0)
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            if (db.rawQuery(
                    "SELECT 1 FROM revisions WHERE revision_id = ${blobLiteral(revision.revisionId)}",
                    null,
                ).use { it.moveToFirst() }
            ) {
                throw SyncException(SyncError.REVISION_ID_COLLISION)
            }
            val aggregate = readAggregate()
            if (aggregate.first >= MAX_LEDGER_REVISIONS ||
                aggregate.second + revision.ciphertext.size > MAX_LEDGER_CIPHERTEXT_BYTES
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val revisionHash = revision.objectHash()
            val row = ContentValues(8).apply {
                put("revision_id", revision.revisionId.toByteArray())
                put("record_id", revision.recordId.toByteArray())
                put("author_device_id", revision.authorDeviceId.toByteArray())
                put("operation", if (revision.operation == Operation.WRITE) 1 else 2)
                put("ciphertext_length", revision.ciphertext.size)
                put("content_hash", revision.contentHash.toByteArray())
                put("signature", revision.signature.toByteArray())
                put("revision_hash", revisionHash.toByteArray())
            }
            db.insertOrThrow("revisions", null, row)
            for (parentId in revision.parentRevisionIds) {
                val edge = ContentValues(2).apply {
                    put("child_id", revision.revisionId.toByteArray())
                    put("parent_id", parentId.toByteArray())
                }
                db.insertOrThrow("parent_edges", null, edge)
            }
            writeCiphertextChunks(revision.revisionId, revision.ciphertext)
        }

        fun validateStoreBounds() {
            ensureActive()
            validateAggregate()
            val pageCount = readPragmaLong(db, "page_count")
            val maximumPages = readPragmaLong(db, "max_page_count")
            if (pageCount !in 1..MAX_DATABASE_PAGES || maximumPages !in 1..MAX_DATABASE_PAGES) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
        }

        private fun readParents(revisionId: ByteString): List<ByteString> {
            val count = db.rawQuery(
                "SELECT COUNT(*) FROM parent_edges WHERE child_id = ${blobLiteral(revisionId)}",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                cursor.getLong(0)
            }
            if (count !in 0..MAX_PARENTS.toLong()) throw SyncException(SyncError.LIMIT_EXCEEDED)
            val parents = ArrayList<ByteString>(count.toInt())
            db.rawQuery(
                "SELECT parent_id, typeof(parent_id) FROM parent_edges " +
                    "WHERE child_id = ${blobLiteral(revisionId)} ORDER BY parent_id LIMIT ${MAX_PARENTS + 1}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) != "blob") throw SyncException(SyncError.INVALID_LEDGER)
                    parents += readFixedBlob(cursor, 0, 16)
                }
            }
            if (parents.size.toLong() != count) throw SyncException(SyncError.INVALID_LEDGER)
            return Collections.unmodifiableList(parents)
        }

        private fun readCiphertext(revisionId: ByteString, expectedLength: Int): ByteArray {
            if (expectedLength !in 0..MAX_CIPHERTEXT_BYTES) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val expectedChunks = if (expectedLength == 0) 0 else
                (expectedLength + CIPHERTEXT_CHUNK_BYTES - 1) / CIPHERTEXT_CHUNK_BYTES
            val totals = db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(length(data)), 0), " +
                    "COALESCE(SUM(CASE WHEN typeof(chunk_index) = 'integer' AND " +
                    "typeof(data) = 'blob' AND length(data) BETWEEN 1 AND $CIPHERTEXT_CHUNK_BYTES " +
                    "THEN 0 ELSE 1 END), 0) FROM revision_ciphertext_chunks " +
                    "WHERE revision_id = ${blobLiteral(revisionId)}",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                Triple(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))
            }
            if (totals.first != expectedChunks.toLong() || totals.second != expectedLength.toLong() ||
                totals.third != 0L
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            val result = ByteArray(expectedLength)
            var offset = 0
            var observedChunks = 0
            try {
                db.rawQuery(
                    "SELECT chunk_index, length(data), data, typeof(chunk_index), typeof(data) " +
                        "FROM revision_ciphertext_chunks WHERE revision_id = ${blobLiteral(revisionId)} " +
                        "ORDER BY chunk_index LIMIT ${expectedChunks + 1}",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val chunkIndex = cursor.getLong(0)
                        val chunkLength = cursor.getLong(1)
                        if (cursor.getString(3) != "integer" || cursor.getString(4) != "blob" ||
                            chunkIndex != observedChunks.toLong() ||
                            chunkLength !in 1..CIPHERTEXT_CHUNK_BYTES.toLong() ||
                            chunkLength > expectedLength - offset
                        ) {
                            throw SyncException(SyncError.INVALID_LEDGER)
                        }
                        val expectedChunkLength = minOf(
                            CIPHERTEXT_CHUNK_BYTES,
                            expectedLength - offset,
                        )
                        if (chunkLength.toInt() != expectedChunkLength) {
                            throw SyncException(SyncError.INVALID_LEDGER)
                        }
                        val chunk = cursor.getBlob(2) ?: throw SyncException(SyncError.INVALID_LEDGER)
                        if (chunk.size != chunkLength.toInt()) {
                            chunk.fill(0)
                            throw SyncException(SyncError.INVALID_LEDGER)
                        }
                        chunk.copyInto(result, offset)
                        offset += chunk.size
                        observedChunks++
                        chunk.fill(0)
                    }
                }
                if (observedChunks != expectedChunks || offset != expectedLength) {
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                return result
            } catch (error: Exception) {
                result.fill(0)
                throw error
            }
        }

        private fun writeCiphertextChunks(revisionId: ByteString, ciphertext: ByteString) {
            if (ciphertext.size > MAX_CIPHERTEXT_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
            val bytes = ciphertext.toByteArray()
            try {
                var offset = 0
                var chunkIndex = 0
                while (offset < bytes.size) {
                    val end = minOf(offset + CIPHERTEXT_CHUNK_BYTES, bytes.size)
                    val chunk = bytes.copyOfRange(offset, end)
                    try {
                        val values = ContentValues(3).apply {
                            put("revision_id", revisionId.toByteArray())
                            put("chunk_index", chunkIndex)
                            put("data", chunk)
                        }
                        db.insertOrThrow("revision_ciphertext_chunks", null, values)
                    } finally {
                        chunk.fill(0)
                    }
                    offset = end
                    chunkIndex++
                }
            } finally {
                bytes.fill(0)
            }
        }

        private fun readAggregate(): Pair<Long, Long> = db.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(ciphertext_length), 0) FROM revisions",
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
            cursor.getLong(0) to cursor.getLong(1)
        }

        private fun validateAggregate() {
            val (count, ciphertextBytes) = readAggregate()
            if (count !in 0..MAX_LEDGER_REVISIONS.toLong() ||
                ciphertextBytes !in 0..MAX_LEDGER_CIPHERTEXT_BYTES.toLong()
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val invalid = db.rawQuery(
                "SELECT COUNT(*) FROM revisions WHERE " +
                    "typeof(revision_id) != 'blob' OR length(revision_id) != 16 OR " +
                    "typeof(record_id) != 'blob' OR length(record_id) != 16 OR " +
                    "typeof(author_device_id) != 'blob' OR length(author_device_id) != 32 OR " +
                    "typeof(operation) != 'integer' OR operation NOT IN (1, 2) OR " +
                    "typeof(ciphertext_length) != 'integer' OR ciphertext_length < 0 OR " +
                    "ciphertext_length > $MAX_CIPHERTEXT_BYTES OR " +
                    "(operation = 1 AND ciphertext_length = 0) OR " +
                    "(operation = 2 AND ciphertext_length != 0) OR " +
                    "typeof(content_hash) != 'blob' OR length(content_hash) != 32 OR " +
                    "typeof(signature) != 'blob' OR length(signature) != 64 OR " +
                    "typeof(revision_hash) != 'blob' OR length(revision_hash) != 32",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                cursor.getLong(0)
            }
            if (invalid != 0L) throw SyncException(SyncError.INVALID_LEDGER)
        }

        private fun ensureActive() {
            if (Thread.currentThread() !== owner) throw SyncException(SyncError.STORAGE)
            if (!active()) throw SyncException(SyncError.STORAGE)
        }
    }

    private data class RevisionRow(
        val recordId: ByteString,
        val authorDeviceId: ByteString,
        val operation: Int,
        val ciphertextLength: Int,
        val contentHash: ByteString,
        val signature: ByteString,
        val revisionHash: ByteString,
    )

    companion object {
        /** Creates a new empty store. Existing databases or any sidecar cause a failure. */
        @JvmStatic
        fun create(context: Context, namespace: String, vaultId: ByteString): AndroidSyncLedgerStore {
            requireBackgroundThread()
            validateNamespace(namespace)
            validateVaultId(vaultId)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                throw SyncException(SyncError.STORAGE)
            }
            val databaseFile = databaseFile(context, namespace)
            return guardedStorage {
                ensureStoreDirectoryForCreate(
                    context,
                    databaseFile.parentFile ?: throw SyncException(SyncError.STORAGE),
                )
                ensureDatabaseFilesSafe(
                    databaseFile,
                    allowJournal = false,
                    requireDatabase = false,
                )
                val descriptor = try {
                    Os.open(
                        databaseFile.path,
                        OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_EXCL or
                            OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
                        PRIVATE_FILE_MODE,
                    )
                } catch (_: ErrnoException) {
                    throw SyncException(SyncError.STORAGE)
                }
                try {
                    Os.fchmod(descriptor, PRIVATE_FILE_MODE)
                } finally {
                    Os.close(descriptor)
                }
                ensureDatabaseFilesSafe(
                    databaseFile,
                    allowJournal = false,
                    requireDatabase = true,
                )
                val db = openDatabase(databaseFile, SQLiteDatabase.OPEN_READWRITE)
                try {
                    db.execSQL("PRAGMA page_size=$SQLITE_PAGE_SIZE")
                    configureWritableDatabase(db)
                    initializeSchema(db, vaultId)
                    restrictPrivateFiles(databaseFile)
                    validateHeader(databaseFile)
                    validateSchemaAndVault(db, vaultId)
                    validatePageBounds(db)
                    ensureDatabaseFilesSafe(
                        databaseFile,
                        allowJournal = true,
                        requireDatabase = true,
                    )
                    AndroidSyncLedgerStore(databaseFile, namespace, vaultId, db)
                } catch (error: Exception) {
                    try {
                        db.close()
                    } catch (_: Exception) {
                        // Preserve only the fixed storage error path.
                    }
                    throw error
                }
            }
        }

        /** Opens an existing store without creating, migrating, resetting, or deleting files. */
        @JvmStatic
        fun openExisting(
            context: Context,
            namespace: String,
            vaultId: ByteString,
        ): AndroidSyncLedgerStore {
            requireBackgroundThread()
            validateNamespace(namespace)
            validateVaultId(vaultId)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                throw SyncException(SyncError.STORAGE)
            }
            val databaseFile = databaseFile(context, namespace)
            return guardedStorage {
                ensureStoreDirectoryExists(
                    context,
                    databaseFile.parentFile ?: throw SyncException(SyncError.STORAGE),
                )
                val before = ensureDatabaseFilesSafe(
                    databaseFile,
                    allowJournal = true,
                    requireDatabase = true,
                )
                validateHeader(databaseFile)
                val readOnly = openDatabase(databaseFile, SQLiteDatabase.OPEN_READONLY)
                try {
                    validateSchemaAndVault(readOnly, vaultId)
                    validatePageBounds(readOnly, requireMaxPageCount = false)
                } finally {
                    readOnly.close()
                }
                val beforeWritableOpen = ensureDatabaseFilesSafe(
                    databaseFile,
                    allowJournal = true,
                    requireDatabase = true,
                )
                validateHeader(databaseFile)
                if (before.device != beforeWritableOpen.device || before.inode != beforeWritableOpen.inode) {
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                val db = openDatabase(databaseFile, SQLiteDatabase.OPEN_READWRITE)
                try {
                    restrictPrivateFiles(databaseFile)
                    ensureDatabaseFilesSafe(
                        databaseFile,
                        allowJournal = true,
                        requireDatabase = true,
                    )
                    validateHeader(databaseFile)
                    configureWritableDatabase(db)
                    validateSchemaAndVault(db, vaultId)
                    validatePageBounds(db)
                    AndroidSyncLedgerStore(databaseFile, namespace, vaultId, db)
                } catch (error: Exception) {
                    try {
                        db.close()
                    } catch (_: Exception) {
                        // Preserve only the fixed storage error path.
                    }
                    throw error
                }
            }
        }

        private const val DATABASE_PREFIX = "kryptopass-sync-ledger-v1-"
        private const val DATABASE_SUFFIX = ".db"
        private const val STORE_DIRECTORY_NAME = "kryptopass-sync-ledgers-v1"
        private const val DATABASE_APPLICATION_ID = 0x4b50_5359
        private const val DATABASE_VERSION = 1
        private const val SQLITE_PAGE_SIZE = 4096L
        private const val MAX_DATABASE_PAGES = 24_576L
        private const val MAX_DATABASE_FILE_BYTES = SQLITE_PAGE_SIZE * MAX_DATABASE_PAGES
        private const val MAX_DATABASE_STORAGE_BYTES = MAX_DATABASE_FILE_BYTES * 2
        private const val MAX_LEDGER_REVISIONS = 10_000
        private const val MAX_LEDGER_CIPHERTEXT_BYTES = 64 * 1024 * 1024
        private const val MAX_CIPHERTEXT_BYTES = 2 * 1024 * 1024
        private const val MAX_PARENTS = 16
        private const val MAX_LEDGER_EDGES = MAX_LEDGER_REVISIONS * MAX_PARENTS
        private const val CIPHERTEXT_CHUNK_BYTES = 48 * 1024
        private const val SQLITE_HEADER_SIZE = 100
        private const val PRIVATE_FILE_MODE = 0x180 // 0600
        private const val PRIVATE_DIR_MODE = 0x1c0 // 0700
        private const val PERMISSION_MASK = 0x1ff
        private const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        private const val OWNER_RW_PERMISSIONS = 0x180
        private const val SQLITE_FORMAT_VERSION = 1
        private const val SQLITE_RESERVED_BYTES = 0
        private const val META_VAULT_ID = "vault_id"

        private const val TABLE_META_SQL =
            "CREATE TABLE ledger_meta (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL) WITHOUT ROWID"
        private const val TABLE_REVISIONS_SQL =
            "CREATE TABLE revisions (revision_id BLOB PRIMARY KEY NOT NULL CHECK(length(revision_id) = 16), " +
                "record_id BLOB NOT NULL CHECK(length(record_id) = 16), " +
                "author_device_id BLOB NOT NULL CHECK(length(author_device_id) = 32), " +
                "operation INTEGER NOT NULL CHECK(operation IN (1, 2)), " +
                "ciphertext_length INTEGER NOT NULL CHECK((operation = 1 AND ciphertext_length BETWEEN 1 AND 2097152) " +
                "OR (operation = 2 AND ciphertext_length = 0)), " +
                "content_hash BLOB NOT NULL CHECK(length(content_hash) = 32), " +
                "signature BLOB NOT NULL CHECK(length(signature) = 64), " +
                "revision_hash BLOB NOT NULL CHECK(length(revision_hash) = 32)) WITHOUT ROWID"
        private const val INDEX_REVISIONS_SQL =
            "CREATE INDEX revisions_by_record ON revisions(record_id, revision_id)"
        private const val TABLE_PARENTS_SQL =
            "CREATE TABLE parent_edges (child_id BLOB NOT NULL CHECK(length(child_id) = 16) " +
                "REFERENCES revisions(revision_id) ON DELETE RESTRICT, " +
                "parent_id BLOB NOT NULL CHECK(length(parent_id) = 16) " +
                "REFERENCES revisions(revision_id) ON DELETE RESTRICT, " +
                "PRIMARY KEY(child_id, parent_id), CHECK(child_id != parent_id)) WITHOUT ROWID"
        private const val INDEX_PARENTS_SQL =
            "CREATE INDEX parent_edges_by_parent ON parent_edges(parent_id)"
        private const val TABLE_CHUNKS_SQL =
            "CREATE TABLE revision_ciphertext_chunks (revision_id BLOB NOT NULL " +
                "REFERENCES revisions(revision_id) ON DELETE RESTRICT, " +
                "chunk_index INTEGER NOT NULL CHECK(chunk_index >= 0), " +
                "data BLOB NOT NULL CHECK(length(data) BETWEEN 1 AND 49152), " +
                "PRIMARY KEY(revision_id, chunk_index)) WITHOUT ROWID"

        private val EXPECTED_SCHEMA = mapOf(
            ("table" to "ledger_meta") to TABLE_META_SQL,
            ("table" to "revisions") to TABLE_REVISIONS_SQL,
            ("index" to "revisions_by_record") to INDEX_REVISIONS_SQL,
            ("table" to "parent_edges") to TABLE_PARENTS_SQL,
            ("index" to "parent_edges_by_parent") to INDEX_PARENTS_SQL,
            ("table" to "revision_ciphertext_chunks") to TABLE_CHUNKS_SQL,
        )

        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        private val PRESERVING_ERROR_HANDLER = object : DatabaseErrorHandler {
            override fun onCorruption(db: SQLiteDatabase) {
                // Throwing prevents Android's default corruption handler from deleting the file.
                throw SyncException(SyncError.INVALID_LEDGER)
            }
        }

        private fun databaseFile(context: Context, namespace: String): File {
            val directory = File(canonicalNoBackupFilesDirectory(context), STORE_DIRECTORY_NAME)
            return File(directory, DATABASE_PREFIX + namespace + DATABASE_SUFFIX)
        }

        private fun canonicalNoBackupFilesDirectory(context: Context): File {
            val frameworkRoot = context.applicationContext.noBackupFilesDir.absoluteFile
            // Keep the framework's existence check, but tolerate system aliases in its spelling.
            if (!frameworkRoot.isDirectory) throw SyncException(SyncError.STORAGE)
            val frameworkStat = Os.lstat(frameworkRoot.path)
            if (frameworkStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                frameworkStat.st_uid != android.os.Process.myUid()
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            val normalizedRoot = frameworkRoot.canonicalFile
            val actualRootStat = Os.lstat(normalizedRoot.path)
            if (actualRootStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                actualRootStat.st_uid != android.os.Process.myUid()
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            return normalizedRoot
        }

        private fun validateNamespace(namespace: String) {
            if (namespace.length !in 1..48 ||
                namespace.any { !(it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-') }
            ) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
        }

        private fun validateVaultId(vaultId: ByteString) {
            if (vaultId.size != 16 || vaultId.toByteArray().all { it == 0.toByte() }) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
        }

        private fun requireBackgroundThread() {
            if (Looper.myLooper() == Looper.getMainLooper()) throw SyncException(SyncError.STORAGE)
        }

        private inline fun <T> guardedStorage(block: () -> T): T = try {
            block()
        } catch (error: SyncException) {
            throw error
        } catch (_: SQLiteDatabaseCorruptException) {
            throw SyncException(SyncError.INVALID_LEDGER)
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
            throw SyncException(SyncError.INVALID_LEDGER)
        } catch (_: SQLiteException) {
            throw SyncException(SyncError.STORAGE)
        }

        private fun ensureStoreDirectoryForCreate(context: Context, directory: File) {
            validateStoreDirectoryLocation(context, directory)
            if (!directory.exists()) {
                try {
                    Os.mkdir(directory.path, PRIVATE_DIR_MODE)
                } catch (error: ErrnoException) {
                    // An explicit concurrent create may have won mkdir; verify it below.
                    if (error.errno != OsConstants.EEXIST) throw error
                }
            }
            ensurePrivateDirectory(directory)
        }

        private fun ensureStoreDirectoryExists(context: Context, directory: File) {
            validateStoreDirectoryLocation(context, directory)
            ensurePrivateDirectory(directory)
        }

        private fun validateStoreDirectoryLocation(context: Context, directory: File) {
            val root = canonicalNoBackupFilesDirectory(context)
            val expected = File(root, STORE_DIRECTORY_NAME).absoluteFile
            if (directory.absoluteFile != expected || directory.parentFile?.absoluteFile != root) {
                throw SyncException(SyncError.STORAGE)
            }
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
                throw SyncException(SyncError.INVALID_LEDGER)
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
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                if (file == databaseFile) {
                    databaseIdentity = FileIdentity(stat.st_dev, stat.st_ino)
                } else {
                    sidecarFound = true
                    if (file.name.endsWith("-wal") || file.name.endsWith("-shm") || !allowJournal) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                }
                combined += stat.st_size
                if (combined > MAX_DATABASE_STORAGE_BYTES) {
                    throw SyncException(SyncError.LIMIT_EXCEEDED)
                }
            }
            if (requireDatabase && databaseIdentity == null || databaseIdentity == null && sidecarFound) {
                throw SyncException(SyncError.INVALID_LEDGER)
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
                    throw SyncException(SyncError.INVALID_LEDGER)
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
                throw SyncException(SyncError.INVALID_LEDGER)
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
                    if (count <= 0) throw SyncException(SyncError.INVALID_LEDGER)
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
                    throw SyncException(SyncError.INVALID_LEDGER)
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
            if (pageSize != SQLITE_PAGE_SIZE) throw SyncException(SyncError.INVALID_LEDGER)
            val maximumPages = readPragmaLong(database, "max_page_count = $MAX_DATABASE_PAGES")
            if (maximumPages > MAX_DATABASE_PAGES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        }

        private fun initializeSchema(database: SQLiteDatabase, vaultId: ByteString) {
            database.execSQL("PRAGMA page_size=$SQLITE_PAGE_SIZE")
            database.execSQL("PRAGMA application_id=$DATABASE_APPLICATION_ID")
            database.execSQL("PRAGMA user_version=$DATABASE_VERSION")
            database.beginTransaction()
            try {
                database.execSQL(TABLE_META_SQL)
                database.execSQL(TABLE_REVISIONS_SQL)
                database.execSQL(INDEX_REVISIONS_SQL)
                database.execSQL(TABLE_PARENTS_SQL)
                database.execSQL(INDEX_PARENTS_SQL)
                database.execSQL(TABLE_CHUNKS_SQL)
                val values = ContentValues(2).apply {
                    put("key", META_VAULT_ID)
                    put("value", vaultId.toByteArray())
                }
                database.insertOrThrow("ledger_meta", null, values)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        private fun validateSchemaAndVault(database: SQLiteDatabase, vaultId: ByteString) {
            if (readPragmaLong(database, "application_id") != DATABASE_APPLICATION_ID.toLong() ||
                readPragmaLong(database, "user_version") != DATABASE_VERSION.toLong() ||
                readPragmaLong(database, "page_size") != SQLITE_PAGE_SIZE
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            val found = LinkedHashMap<Pair<String, String>, String>()
            database.rawQuery(
                "SELECT type, name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' " +
                    "ORDER BY type, name LIMIT ${EXPECTED_SCHEMA.size + 1}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val type = cursor.getString(0) ?: throw SyncException(SyncError.INVALID_LEDGER)
                    val name = cursor.getString(1) ?: throw SyncException(SyncError.INVALID_LEDGER)
                    val sql = cursor.getString(2) ?: throw SyncException(SyncError.INVALID_LEDGER)
                    if (found.put(type to name, normalizeSql(sql)) != null) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                    if (found.size > EXPECTED_SCHEMA.size) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                }
            }
            if (found.size != EXPECTED_SCHEMA.size) throw SyncException(SyncError.INVALID_LEDGER)
            for ((key, sql) in EXPECTED_SCHEMA) {
                if (found[key] != normalizeSql(sql)) throw SyncException(SyncError.INVALID_LEDGER)
            }
            validateTableColumns(database)
            validateDatabaseIntegrity(database)
            val entries = database.rawQuery(
                "SELECT value, typeof(value) FROM ledger_meta WHERE key = ? LIMIT 2",
                arrayOf(META_VAULT_ID),
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                if (cursor.getString(1) != "blob") throw SyncException(SyncError.INVALID_LEDGER)
                val bytes = cursor.getBlob(0) ?: throw SyncException(SyncError.INVALID_LEDGER)
                if (bytes.size != 16 || cursor.moveToNext()) {
                    bytes.fill(0)
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                bytes.toByteString().also { bytes.fill(0) }
            }
            val metaCount = database.rawQuery("SELECT COUNT(*) FROM ledger_meta", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                cursor.getLong(0)
            }
            if (metaCount != 1L) throw SyncException(SyncError.INVALID_LEDGER)
            if (entries != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
        }

        private fun validateDatabaseIntegrity(database: SQLiteDatabase) {
            val quickCheckOk = database.rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                val valid = cursor.getString(0) == "ok"
                valid && !cursor.moveToNext()
            }
            if (!quickCheckOk) throw SyncException(SyncError.INVALID_LEDGER)
            database.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                if (cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
            }
        }

        private fun validateTableColumns(database: SQLiteDatabase) {
            validateColumns(
                database,
                "ledger_meta",
                listOf("key" to "TEXT", "value" to "BLOB"),
                listOf(1, 0),
            )
            validateColumns(
                database,
                "revisions",
                listOf(
                    "revision_id" to "BLOB",
                    "record_id" to "BLOB",
                    "author_device_id" to "BLOB",
                    "operation" to "INTEGER",
                    "ciphertext_length" to "INTEGER",
                    "content_hash" to "BLOB",
                    "signature" to "BLOB",
                    "revision_hash" to "BLOB",
                ),
                listOf(1, 0, 0, 0, 0, 0, 0, 0),
            )
            validateColumns(
                database,
                "parent_edges",
                listOf("child_id" to "BLOB", "parent_id" to "BLOB"),
                listOf(1, 2),
            )
            validateColumns(
                database,
                "revision_ciphertext_chunks",
                listOf("revision_id" to "BLOB", "chunk_index" to "INTEGER", "data" to "BLOB"),
                listOf(1, 2, 0),
            )
        }

        private fun validateColumns(
            database: SQLiteDatabase,
            table: String,
            expected: List<Pair<String, String>>,
            primaryKeys: List<Int>,
        ) {
            database.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                var index = 0
                while (cursor.moveToNext()) {
                    if (index >= expected.size) throw SyncException(SyncError.INVALID_LEDGER)
                    val (name, type) = expected[index]
                    if (cursor.getString(1) != name || cursor.getString(2).uppercase(Locale.ROOT) != type ||
                        cursor.getInt(3) != 1 || !cursor.isNull(4) ||
                        cursor.getInt(5) != primaryKeys[index]
                    ) {
                        throw SyncException(SyncError.INVALID_LEDGER)
                    }
                    index++
                }
                if (index != expected.size) throw SyncException(SyncError.INVALID_LEDGER)
            }
        }

        private fun validatePageBounds(
            database: SQLiteDatabase,
            requireMaxPageCount: Boolean = true,
        ) {
            val pageCount = readPragmaLong(database, "page_count")
            val maximumPages = readPragmaLong(database, "max_page_count")
            if (pageCount !in 1..MAX_DATABASE_PAGES ||
                requireMaxPageCount && maximumPages !in 1..MAX_DATABASE_PAGES
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
        }

        private fun readPragmaLong(database: SQLiteDatabase, pragma: String): Long =
            database.rawQuery("PRAGMA $pragma", null).use { cursor ->
                if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_LEDGER)
                cursor.getLong(0)
            }

        private fun blobLiteral(value: ByteString): String = "X'${value.hex()}'"

        private fun readFixedBlob(cursor: Cursor, column: Int, length: Int): ByteString {
            if (cursor.getType(column) != Cursor.FIELD_TYPE_BLOB) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            val bytes = cursor.getBlob(column) ?: throw SyncException(SyncError.INVALID_LEDGER)
            if (bytes.size != length) {
                bytes.fill(0)
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            return try {
                bytes.toByteString()
            } finally {
                bytes.fill(0)
            }
        }

        private fun normalizeSql(sql: String): String = sql
            .filterNot { it.isWhitespace() || it == '`' || it == '"' || it == '[' || it == ']' }
            .lowercase(Locale.ROOT)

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
