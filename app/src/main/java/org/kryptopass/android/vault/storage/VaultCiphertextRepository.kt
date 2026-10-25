package org.kryptopass.android.vault.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import java.io.File
import java.util.Locale
import java.util.UUID

/** Public record metadata; this repository stores no record titles, names, or plaintext fields. */
class VaultCiphertextRecordInfo internal constructor(
    val recordId: String,
    val revision: Long,
) {
    override fun toString(): String = "VaultCiphertextRecordInfo(recordId=$recordId, revision=$revision)"
}

/** One opaque ciphertext row. The ciphertext getter returns a new caller-owned array each time. */
class StoredVaultCiphertext internal constructor(
    val recordId: String,
    val revision: Long,
    ciphertext: ByteArray,
) {
    private val ciphertextBytes = ciphertext.copyOf()

    val ciphertext: ByteArray
        get() = ciphertextBytes.copyOf()

    override fun toString(): String =
        "StoredVaultCiphertext(recordId=$recordId, revision=$revision, ciphertext=<redacted>)"
}

/**
 * Local transactional storage for opaque OpenPGP ciphertext only. Revisions are local CAS counters,
 * not causal sync versions. Call methods off the main thread because SQLite I/O is synchronous.
 */
class VaultCiphertextRepository(context: Context) : AutoCloseable {
    private val applicationContext = context.applicationContext
    private val databaseFile = File(applicationContext.noBackupFilesDir, DATABASE_NAME)
    private val helper = VaultDatabaseHelper(applicationContext, databaseFile.absolutePath)

    /**
     * Creates at revision 1 when [expectedRevision] is null, or updates only the exact current
     * revision and returns current+1. A null expected revision never overwrites an existing row.
     */
    fun put(
        recordId: String,
        expectedRevision: Long?,
        ciphertext: ByteArray,
    ): SecurityResult<Long> {
        if (!isSupportedApi()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        if (!isCanonicalUuid(recordId) || expectedRevision != null && expectedRevision < 1) {
            return failure(SecurityError.INVALID_OPERATION)
        }
        if (ciphertext.isEmpty() || ciphertext.size > MAX_CIPHERTEXT_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        val ownedCiphertext = ciphertext.copyOf()
        return try {
            ensureDatabaseFilesSafe()
            validateExistingDatabaseReadOnly()
            val database = openWritableDatabase()
            database.beginTransaction()
            try {
                val aggregate = readAggregate(database)
                val current = readRowMetadata(database, recordId)
                val nextRevision: Long
                if (current == null) {
                    if (expectedRevision != null) return failure(SecurityError.NOT_FOUND)
                    if (aggregate.recordCount >= MAX_RECORD_COUNT) {
                        return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
                    }
                    nextRevision = 1L
                } else {
                    if (expectedRevision == null) return failure(SecurityError.ALREADY_EXISTS)
                    if (expectedRevision != current.revision) {
                        return failure(SecurityError.INVALID_OPERATION)
                    }
                    if (current.revision == Long.MAX_VALUE) {
                        return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
                    }
                    nextRevision = current.revision + 1
                }

                val oldLength = current?.ciphertextLength ?: 0L
                val nextTotal = aggregate.ciphertextBytes - oldLength + ownedCiphertext.size
                if (nextTotal > MAX_TOTAL_CIPHERTEXT_BYTES) {
                    return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
                }

                val values = ContentValues(3).apply {
                    put(COLUMN_RECORD_ID, recordId)
                    put(COLUMN_REVISION, nextRevision)
                    put(COLUMN_CIPHERTEXT, ownedCiphertext)
                }
                val written = if (current == null) {
                    database.insertOrThrow(TABLE_NAME, null, values)
                    1
                } else {
                    database.update(
                        TABLE_NAME,
                        values,
                        "$COLUMN_RECORD_ID = ? AND $COLUMN_REVISION = ?",
                        arrayOf(recordId, current.revision.toString()),
                    )
                }
                if (written != 1) return failure(SecurityError.INVALID_OPERATION)
                database.setTransactionSuccessful()
                SecurityResult.Success(nextRevision)
            } finally {
                database.endTransaction()
            }
        } catch (_: LocalDatabaseCorruption) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: LocalStorageUnavailable) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } catch (_: SQLiteDatabaseCorruptException) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: SQLiteException) {
            failure(SecurityError.STORAGE_FAILURE)
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        } finally {
            ownedCiphertext.fill(0)
        }
    }

    /** Lists only UUID and local revision metadata, bounded to 1,000 records. */
    fun listIds(): SecurityResult<List<VaultCiphertextRecordInfo>> {
        if (!isSupportedApi()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return try {
            ensureDatabaseFilesSafe()
            validateExistingDatabaseReadOnly()
            val database = openReadableDatabase()
            database.beginTransactionNonExclusive()
            try {
                val aggregate = readAggregate(database)
                val rows = ArrayList<VaultCiphertextRecordInfo>(aggregate.recordCount.toInt())
                var observedBytes = 0L
                database.rawQuery(
                    "SELECT $COLUMN_RECORD_ID, $COLUMN_REVISION, length($COLUMN_CIPHERTEXT), " +
                        "typeof($COLUMN_RECORD_ID), typeof($COLUMN_REVISION), typeof($COLUMN_CIPHERTEXT) " +
                        "FROM $TABLE_NAME ORDER BY $COLUMN_RECORD_ID LIMIT ${MAX_RECORD_COUNT + 1}",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: throw LocalDatabaseCorruption()
                        val revision = cursor.getLong(1)
                        val ciphertextLength = cursor.getLong(2)
                        if (cursor.getString(3) != "text" || cursor.getString(4) != "integer" ||
                            cursor.getString(5) != "blob" || !isCanonicalUuid(id) || revision < 1 ||
                            ciphertextLength !in 1..MAX_CIPHERTEXT_BYTES.toLong()
                        ) {
                            throw LocalDatabaseCorruption()
                        }
                        observedBytes += ciphertextLength
                        if (observedBytes > MAX_TOTAL_CIPHERTEXT_BYTES) throw LocalDatabaseCorruption()
                        rows += VaultCiphertextRecordInfo(id, revision)
                    }
                }
                if (rows.size.toLong() != aggregate.recordCount ||
                    observedBytes != aggregate.ciphertextBytes
                ) {
                    throw LocalDatabaseCorruption()
                }
                database.setTransactionSuccessful()
                SecurityResult.Success(rows)
            } finally {
                database.endTransaction()
            }
        } catch (_: LocalDatabaseCorruption) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: LocalStorageUnavailable) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } catch (_: SQLiteDatabaseCorruptException) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: SQLiteException) {
            failure(SecurityError.STORAGE_FAILURE)
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }
    }

    /** Returns a defensive-copy ciphertext row, or null only when the UUID is absent. */
    fun get(recordId: String): SecurityResult<StoredVaultCiphertext?> {
        if (!isSupportedApi()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        if (!isCanonicalUuid(recordId)) return failure(SecurityError.INVALID_OPERATION)
        return try {
            ensureDatabaseFilesSafe()
            validateExistingDatabaseReadOnly()
            val database = openReadableDatabase()
            database.beginTransactionNonExclusive()
            try {
                readAggregate(database)
                val metadata = readRowMetadata(database, recordId)
                if (metadata == null) {
                    database.setTransactionSuccessful()
                    return SecurityResult.Success(null)
                }
                val ciphertext = database.rawQuery(
                    "SELECT $COLUMN_CIPHERTEXT FROM $TABLE_NAME WHERE $COLUMN_RECORD_ID = ?",
                    arrayOf(recordId),
                ).use { cursor ->
                    if (!cursor.moveToFirst()) throw LocalDatabaseCorruption()
                    if (cursor.getType(0) != Cursor.FIELD_TYPE_BLOB) throw LocalDatabaseCorruption()
                    cursor.getBlob(0) ?: throw LocalDatabaseCorruption()
                }
                if (ciphertext.size.toLong() != metadata.ciphertextLength ||
                    ciphertext.isEmpty() || ciphertext.size > MAX_CIPHERTEXT_BYTES
                ) {
                    ciphertext.fill(0)
                    throw LocalDatabaseCorruption()
                }
                val stored = try {
                    StoredVaultCiphertext(recordId, metadata.revision, ciphertext)
                } finally {
                    ciphertext.fill(0)
                }
                database.setTransactionSuccessful()
                SecurityResult.Success(stored)
            } finally {
                database.endTransaction()
            }
        } catch (_: LocalDatabaseCorruption) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: LocalStorageUnavailable) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } catch (_: SQLiteDatabaseCorruptException) {
            failure(SecurityError.CORRUPT_RECORD)
        } catch (_: SQLiteException) {
            failure(SecurityError.STORAGE_FAILURE)
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }
    }

    override fun close() {
        try {
            helper.close()
        } catch (_: Exception) {
            // Closing has no secret-bearing details to report.
        }
    }

    private fun readRowMetadata(database: SQLiteDatabase, recordId: String): RowMetadata? =
        database.rawQuery(
            "SELECT $COLUMN_REVISION, length($COLUMN_CIPHERTEXT), " +
                "typeof($COLUMN_RECORD_ID), typeof($COLUMN_REVISION), typeof($COLUMN_CIPHERTEXT) " +
                "FROM $TABLE_NAME WHERE $COLUMN_RECORD_ID = ?",
            arrayOf(recordId),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val revision = cursor.getLong(0)
            val length = cursor.getLong(1)
            if (cursor.getString(2) != "text" || cursor.getString(3) != "integer" ||
                cursor.getString(4) != "blob" || revision < 1 ||
                length !in 1..MAX_CIPHERTEXT_BYTES.toLong() || cursor.moveToNext()
            ) {
                throw LocalDatabaseCorruption()
            }
            RowMetadata(revision, length)
        }

    private fun readAggregate(database: SQLiteDatabase): DatabaseAggregate =
        database.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(length($COLUMN_CIPHERTEXT)), 0), " +
                "COALESCE(SUM(CASE WHEN typeof($COLUMN_RECORD_ID) = 'text' AND " +
                "typeof($COLUMN_REVISION) = 'integer' AND typeof($COLUMN_CIPHERTEXT) = 'blob' " +
                "THEN 0 ELSE 1 END), 0), " +
                "COALESCE(SUM(CASE WHEN length($COLUMN_CIPHERTEXT) BETWEEN 1 AND " +
                "$MAX_CIPHERTEXT_BYTES THEN 0 ELSE 1 END), 0) FROM $TABLE_NAME",
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw LocalDatabaseCorruption()
            val count = cursor.getLong(0)
            val bytes = cursor.getLong(1)
            val invalidTypes = cursor.getLong(2)
            val invalidLengths = cursor.getLong(3)
            if (count !in 0..MAX_RECORD_COUNT.toLong() || bytes !in 0..MAX_TOTAL_CIPHERTEXT_BYTES ||
                invalidTypes != 0L || invalidLengths != 0L ||
                cursor.moveToNext()
            ) {
                throw LocalDatabaseCorruption()
            }
            DatabaseAggregate(count, bytes)
        }

    private fun openWritableDatabase(): SQLiteDatabase {
        val existedBeforeOpen = databaseFile.exists()
        val database = helper.writableDatabase
        if (!existedBeforeOpen) setCreatedDatabasePermissions()
        ensureDatabaseFilesSafe(requireDatabase = true)
        return database
    }

    private fun openReadableDatabase(): SQLiteDatabase {
        val existedBeforeOpen = databaseFile.exists()
        val database = helper.readableDatabase
        if (!existedBeforeOpen) setCreatedDatabasePermissions()
        ensureDatabaseFilesSafe(requireDatabase = true)
        return database
    }

    /** SQLite may create new DB files with platform defaults broader than this store permits. */
    private fun setCreatedDatabasePermissions() {
        for ((file, _) in databaseFiles()) {
            val stat = try {
                Os.lstat(file.path)
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) continue
                throw error
            }
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                stat.st_uid != android.os.Process.myUid()
            ) {
                throw LocalDatabaseCorruption()
            }
            Os.chmod(file.path, PRIVATE_FILE_MODE)
        }
    }

    /** Checks the database and sidecars before SQLite can open or recover them. */
    private fun ensureDatabaseFilesSafe(requireDatabase: Boolean = false) {
        if (!isSupportedApi()) throw LocalStorageUnavailable()
        val parent = databaseFile.parentFile ?: throw IllegalStateException()
        val directoryStat = Os.lstat(parent.path)
        val groupHasAccess = directoryStat.st_mode and GROUP_PERMISSIONS != 0
        // Android owns noBackupFilesDir's mode and normally creates it as 0771. The app's
        // own group may access it; other UIDs may traverse, but must not list or write it.
        // Database/sidecar files still require owner-only read/write permissions below.
        if (directoryStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
            directoryStat.st_uid != android.os.Process.myUid() ||
            (groupHasAccess && directoryStat.st_gid != android.os.Process.myUid()) ||
            directoryStat.st_mode and OWNER_RWX_PERMISSIONS != OWNER_RWX_PERMISSIONS ||
            directoryStat.st_mode and OTHER_READ_WRITE_PERMISSIONS != 0
        ) {
            throw LocalDatabaseCorruption()
        }
        var combinedSize = 0L
        var databaseExists = false
        var sidecarExists = false
        for ((file, maximum) in databaseFiles()) {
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
                throw LocalDatabaseCorruption()
            }
            if (file == databaseFile) {
                databaseExists = true
            } else {
                sidecarExists = true
            }
            combinedSize += stat.st_size
            if (combinedSize > MAX_DATABASE_STORAGE_BYTES) throw LocalDatabaseCorruption()
        }
        if ((!databaseExists && sidecarExists) || (requireDatabase && !databaseExists)) {
            throw LocalDatabaseCorruption()
        }
    }

    /** Preflights an existing DB in read-only mode so mismatched metadata is never rewritten. */
    private fun validateExistingDatabaseReadOnly() {
        if (!databaseFile.exists()) return
        validateDatabaseHeader()
        val database = try {
            SQLiteDatabase.openDatabase(
                databaseFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
                PRESERVING_ERROR_HANDLER,
            )
        } catch (_: SQLiteDatabaseCorruptException) {
            throw LocalDatabaseCorruption()
        }
        database.use {
            validateDatabaseIdentityAndSchema(it)
        }
    }

    /** Rejects malformed or foreign SQLite headers before native open can create/recover sidecars. */
    private fun validateDatabaseHeader() {
        val stat = try {
            Os.lstat(databaseFile.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return
            throw error
        }
        if (stat.st_size < SQLITE_HEADER_SIZE || stat.st_size > MAX_DATABASE_FILE_BYTES) {
            throw LocalDatabaseCorruption()
        }
        val descriptor = Os.open(
            databaseFile.path,
            OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
            0,
        )
        val header = ByteArray(SQLITE_HEADER_SIZE)
        try {
            var offset = 0
            while (offset < header.size) {
                val count = Os.read(descriptor, header, offset, header.size - offset)
                if (count <= 0) throw LocalDatabaseCorruption()
                offset += count
            }
            if (!header.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) {
                throw LocalDatabaseCorruption()
            }
            val pageSizeEncoding = readUnsignedShort(header, 16)
            val pageSize = if (pageSizeEncoding == 1) 65_536 else pageSizeEncoding
            if (pageSize !in 512..65_536 || (pageSize and (pageSize - 1)) != 0 ||
                stat.st_size % pageSize != 0L || header[18].toInt() != SQLITE_FORMAT_VERSION ||
                header[19].toInt() != SQLITE_FORMAT_VERSION || header[20].toInt() != 0 ||
                readInt(header, 60) != DATABASE_VERSION ||
                readInt(header, 68) != DATABASE_APPLICATION_ID
            ) {
                throw LocalDatabaseCorruption()
            }
        } finally {
            header.fill(0)
            try {
                Os.close(descriptor)
            } catch (_: Exception) {
                // The validation result remains authoritative if close reports a transient error.
            }
        }
    }

    private fun isSupportedApi(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    private fun databaseFiles(): List<Pair<File, Long>> = listOf(
        databaseFile to MAX_DATABASE_FILE_BYTES,
        File("${databaseFile.path}-journal") to MAX_DATABASE_SIDECAR_BYTES,
        File("${databaseFile.path}-wal") to MAX_DATABASE_SIDECAR_BYTES,
        File("${databaseFile.path}-shm") to MAX_DATABASE_SIDECAR_BYTES,
    )

    private class VaultDatabaseHelper(context: Context, path: String) : SQLiteOpenHelper(
        context,
        path,
        null,
        DATABASE_VERSION,
        PRESERVING_ERROR_HANDLER,
    ) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("PRAGMA page_size = $SQLITE_PAGE_SIZE")
            val pageSize = pragmaLong(db, "page_size")
            if (pageSize !in 512..65_536) throw LocalDatabaseCorruption()
            val maximumPages = MAX_DATABASE_FILE_BYTES / pageSize
            val effectiveMaximumPages = pragmaLong(db, "max_page_count = $maximumPages")
            if (effectiveMaximumPages > maximumPages) throw LocalDatabaseCorruption()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(CREATE_TABLE_SQL)
            db.execSQL("PRAGMA application_id = $DATABASE_APPLICATION_ID")
        }

        override fun onOpen(db: SQLiteDatabase) {
            super.onOpen(db)
            validateDatabaseIdentityAndSchema(db)
            setPermissionsAfterValidatedOpen(db.path)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw IllegalStateException()
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw IllegalStateException()
        }
    }

    private data class RowMetadata(val revision: Long, val ciphertextLength: Long)
    private data class DatabaseAggregate(val recordCount: Long, val ciphertextBytes: Long)
    private class LocalDatabaseCorruption : RuntimeException()
    private class LocalStorageUnavailable : Exception()

    private companion object {
        const val DATABASE_NAME = "kryptopass-vault-ciphertext-v1.db"
        const val DATABASE_VERSION = 1
        const val TABLE_NAME = "vault_ciphertexts"
        const val ANDROID_METADATA_TABLE = "android_metadata"
        const val COLUMN_RECORD_ID = "record_id"
        const val COLUMN_REVISION = "revision"
        const val COLUMN_CIPHERTEXT = "ciphertext"
        const val MAX_CIPHERTEXT_BYTES = 2 * 1024 * 1024
        const val MAX_RECORD_COUNT = 1_000
        const val MAX_TOTAL_CIPHERTEXT_BYTES = 32L * 1024 * 1024
        const val PERMISSION_MASK = 0x1ff
        const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        const val GROUP_PERMISSIONS = 0x38 // 0070
        const val OWNER_RW_PERMISSIONS = 0x180
        const val OWNER_RWX_PERMISSIONS = 0x1c0 // 0700
        const val OTHER_READ_WRITE_PERMISSIONS = 0x06 // 0006
        const val DATABASE_APPLICATION_ID = 0x4b505631
        const val SQLITE_PAGE_SIZE = 4096L
        const val MAX_DATABASE_FILE_BYTES = 64L * 1024 * 1024
        const val MAX_DATABASE_STORAGE_BYTES = 128L * 1024 * 1024
        const val MAX_DATABASE_SIDECAR_BYTES = 64L * 1024 * 1024
        const val PRIVATE_FILE_MODE = 0x180 // 0600
        const val SQLITE_HEADER_SIZE = 100
        const val SQLITE_FORMAT_VERSION = 1
        const val EXPECTED_SCHEMA_SQL =
            "CREATE TABLE vault_ciphertexts (record_id TEXT NOT NULL PRIMARY KEY, " +
                "revision INTEGER NOT NULL CHECK (revision > 0), ciphertext BLOB NOT NULL " +
                "CHECK (length(ciphertext) BETWEEN 1 AND 2097152)) WITHOUT ROWID"
        const val EXPECTED_ANDROID_METADATA_SCHEMA_SQL =
            "CREATE TABLE android_metadata (locale TEXT)"
        const val MAX_PLATFORM_LOCALE_BYTES = 128
        const val CREATE_TABLE_SQL =
            "CREATE TABLE $TABLE_NAME (" +
                "$COLUMN_RECORD_ID TEXT NOT NULL PRIMARY KEY, " +
                "$COLUMN_REVISION INTEGER NOT NULL CHECK ($COLUMN_REVISION > 0), " +
                "$COLUMN_CIPHERTEXT BLOB NOT NULL " +
                "CHECK (length($COLUMN_CIPHERTEXT) BETWEEN 1 AND $MAX_CIPHERTEXT_BYTES)" +
                ") WITHOUT ROWID"
        val PRESERVING_ERROR_HANDLER = object : DatabaseErrorHandler {
            override fun onCorruption(db: SQLiteDatabase) {
                throw LocalDatabaseCorruption()
            }
        }
        val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        private fun setPermissionsAfterValidatedOpen(path: String) {
            for (file in listOf(
                File(path),
                File("$path-journal"),
                File("$path-wal"),
                File("$path-shm"),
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
                    throw LocalDatabaseCorruption()
                }
                Os.chmod(file.path, PRIVATE_FILE_MODE)
            }
        }

        fun isCanonicalUuid(value: String): Boolean = try {
            value.length == 36 && UUID.fromString(value).toString() == value
        } catch (_: Exception) {
            false
        }

        private fun pragmaLong(database: SQLiteDatabase, pragma: String): Long =
            database.rawQuery("PRAGMA $pragma", null).use { cursor ->
                if (!cursor.moveToFirst()) throw LocalDatabaseCorruption()
                cursor.getLong(0)
            }

        private fun readUnsignedShort(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        private fun readInt(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        fun validateDatabaseIdentityAndSchema(database: SQLiteDatabase) {
            if (pragmaLong(database, "application_id") != DATABASE_APPLICATION_ID.toLong() ||
                pragmaLong(database, "user_version") != DATABASE_VERSION.toLong()
            ) {
                throw LocalDatabaseCorruption()
            }

            val objects = ArrayList<Pair<String, String>>(2)
            database.rawQuery(
                "SELECT type, name, sql FROM sqlite_master " +
                    "WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val type = cursor.getString(0) ?: throw LocalDatabaseCorruption()
                    val name = cursor.getString(1) ?: throw LocalDatabaseCorruption()
                    val sql = cursor.getString(2) ?: throw LocalDatabaseCorruption()
                    objects += type to name
                    val expectedSql = when (name) {
                        TABLE_NAME -> EXPECTED_SCHEMA_SQL
                        ANDROID_METADATA_TABLE -> EXPECTED_ANDROID_METADATA_SCHEMA_SQL
                        else -> throw LocalDatabaseCorruption()
                    }
                    if (type != "table" || normalizeSql(sql) != normalizeSql(expectedSql)) {
                        throw LocalDatabaseCorruption()
                    }
                }
            }
            val expectedObjects = listOf("table" to TABLE_NAME)
            val expectedObjectsWithPlatformLocale = listOf(
                "table" to ANDROID_METADATA_TABLE,
                "table" to TABLE_NAME,
            )
            if (objects != expectedObjects && objects != expectedObjectsWithPlatformLocale) {
                throw LocalDatabaseCorruption()
            }

            val expectedColumns = listOf(
                Triple(COLUMN_RECORD_ID, "TEXT", 1),
                Triple(COLUMN_REVISION, "INTEGER", 0),
                Triple(COLUMN_CIPHERTEXT, "BLOB", 0),
            )
            database.rawQuery("PRAGMA table_info($TABLE_NAME)", null).use { cursor ->
                var index = 0
                while (cursor.moveToNext()) {
                    if (index >= expectedColumns.size) throw LocalDatabaseCorruption()
                    val expected = expectedColumns[index]
                    val name = cursor.getString(1)
                    val type = cursor.getString(2)
                    val notNull = cursor.getInt(3)
                    val defaultValueIsNull = cursor.isNull(4)
                    val primaryKey = cursor.getInt(5)
                    val expectedPrimaryKey = if (index == 0) 1 else 0
                    if (name != expected.first || type != expected.second || notNull != 1 ||
                        !defaultValueIsNull || primaryKey != expectedPrimaryKey
                    ) {
                        throw LocalDatabaseCorruption()
                    }
                    index += 1
                }
                if (index != expectedColumns.size) throw LocalDatabaseCorruption()
            }
            if (objects.size == expectedObjectsWithPlatformLocale.size) {
                validateAndroidLocaleMetadata(database)
            }
        }

        private fun validateAndroidLocaleMetadata(database: SQLiteDatabase) {
            database.rawQuery("PRAGMA table_info($ANDROID_METADATA_TABLE)", null).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getString(1) != "locale" ||
                    cursor.getString(2) != "TEXT" || cursor.getInt(3) != 0 ||
                    !cursor.isNull(4) || cursor.getInt(5) != 0 || cursor.moveToNext()
                ) {
                    throw LocalDatabaseCorruption()
                }
            }
            database.rawQuery(
                "SELECT typeof(locale), length(CAST(locale AS BLOB)) " +
                    "FROM $ANDROID_METADATA_TABLE LIMIT 2",
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val valueType = cursor.getString(0)
                    val valueLength = cursor.getLong(1)
                    if (valueType != "text" ||
                        valueLength !in 1..MAX_PLATFORM_LOCALE_BYTES.toLong() || cursor.moveToNext()
                    ) {
                        throw LocalDatabaseCorruption()
                    }
                }
            }
        }

        private fun normalizeSql(sql: String): String =
            sql.lowercase(Locale.ROOT).filterNot(Char::isWhitespace)
    }
}
