package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import java.io.File
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** What makes a file a vault: its mark, its version and its tables. The same for who looks at it and who opens it. */
internal object VaultLayout {
    const val VERSION = 1
    const val PAGE_SIZE = 4096L
    private const val APPLICATION_ID = 0x4b50_5332
    private const val HEADER_SIZE = 100
    private const val FORMAT_VERSION = 1
    private const val RESERVED_BYTES = 0
    private val MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /**
     * Read raw, without SQLite: opening a file that is not ours could change it.
     *
     * @return the version of one that has our mark. Null if it is not one.
     * @throws android.system.ErrnoException if the disk does not give it.
     */
    fun userVersion(file: File): Int? {
        val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW, 0)
        val header = ByteArray(HEADER_SIZE)
        try {
            var offset = 0
            while (offset < header.size) {
                val count = Os.read(descriptor, header, offset, header.size - offset)
                if (count <= 0) return null
                offset += count
            }
            val ours = header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) &&
                readUnsignedShort(header, 16) == PAGE_SIZE.toInt() &&
                header[18].toInt() == FORMAT_VERSION &&
                header[19].toInt() == FORMAT_VERSION &&
                header[20].toInt() == RESERVED_BYTES &&
                readInt(header, 68) == APPLICATION_ID
            return if (ours) readInt(header, 60) else null
        } finally {
            header.fill(0)
            Os.close(descriptor)
        }
    }

    fun tables(database: SQLiteDatabase): Set<String> {
        val tables = HashSet<String>()
        database.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        return tables
    }

    /** Versions and deletion marks. */
    fun objects(database: SQLiteDatabase): Int = database.rawQuery(
        "SELECT (SELECT COUNT(*) FROM versions) + (SELECT COUNT(*) FROM deletions)", null,
    ).use { cursor ->
        if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_STORE)
        cursor.getInt(0)
    }

    fun contents(database: SQLiteDatabase): VaultFile.Present {
        val keys = HashSet<String>()
        database.rawQuery("SELECT fingerprint FROM version_recipients UNION SELECT fingerprint FROM deletion_recipients", null).use { cursor ->
            while (cursor.moveToNext()) keys += cursor.getBlob(0).toByteString().hex().uppercase()
        }
        return VaultFile.Present(objects(database), keys)
    }

    fun initialize(database: SQLiteDatabase) {
        database.execSQL("PRAGMA application_id=$APPLICATION_ID")
        database.execSQL("PRAGMA user_version=$VERSION")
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

    private fun readUnsignedShort(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        (readUnsignedShort(bytes, offset) shl 16) or readUnsignedShort(bytes, offset + 2)

    val TABLES = setOf(
        "versions", "version_parents", "version_recipients", "version_attachments", "blobs", "blob_chunks",
        "deletions", "deletion_recipients", "peer_records", "device_certificates", "device_revocations",
        "set_aside", "set_aside_chunks", "recoverable", "recoverable_chunks",
        "icons", "icon_chunks",
    )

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
        """CREATE TABLE icons (
            id BLOB PRIMARY KEY NOT NULL,
            fingerprint BLOB NOT NULL,
            size INTEGER NOT NULL
        )""",
        """CREATE TABLE icon_chunks (
            id BLOB NOT NULL REFERENCES icons(id) ON DELETE CASCADE,
            chunk INTEGER NOT NULL,
            data BLOB NOT NULL,
            PRIMARY KEY(id, chunk)
        )""",
        "CREATE INDEX icons_by_key ON icons(fingerprint)",
        "CREATE INDEX set_aside_by_record ON set_aside(record_id)",
        "CREATE INDEX versions_by_record ON versions(record_id)",
        "CREATE INDEX version_parents_by_parent ON version_parents(parent_id)",
    )
}
