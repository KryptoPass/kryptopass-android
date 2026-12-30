package org.kryptopass.store

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import java.io.DataInputStream
import java.io.File
import okio.ByteString
import org.json.JSONArray
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.core.Vault

/** Builds Desktop's snapshot from a single consistent Android store view. */
object DesktopBackupSnapshot {
    private val MAGIC = "KryptoPass backup 1\u0000".toByteArray(Charsets.US_ASCII)
    private const val MAX_PLAINTEXT = 64 * 1024 * 1024
    private const val DESKTOP_APPLICATION_ID = 0x4b50_5331
    internal const val DESKTOP_SCHEMA_VERSION = 2

    fun create(context: Context, source: AndroidVaultStore, defaultFingerprint: String): ByteArray {
        val directory = context.noBackupFilesDir
        val file = File.createTempFile("kp-backup-", ".sqlite", directory)
        Os.chmod(file.path, 0x180)
        try {
            source.withSnapshot { view ->
                val snapshot = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
                try {
                    snapshot.setForeignKeyConstraintsEnabled(true)
                    snapshot.execSQL("PRAGMA application_id=$DESKTOP_APPLICATION_ID")
                    snapshot.execSQL("PRAGMA user_version=$DESKTOP_SCHEMA_VERSION")
                    val schemaText = context.assets.open("kryptopass-desktop-schema.json").bufferedReader().use { it.readText() }
                    val statements = JSONArray(schemaText)
                    snapshot.beginTransaction()
                    try {
                        for (i in 0 until statements.length()) snapshot.execSQL(statements.getString(i))
                        val index = view.index()
                        fun uuid(bytes: ByteString) = Vault.uuid(bytes).toString()
                        fun fingerprint(bytes: ByteString) = bytes.hex().uppercase(java.util.Locale.ROOT)
                        val versions = index.versions.map { meta ->
                            val version = view.version(meta.versionId) ?: throw SyncException(SyncError.INVALID_STORE)
                            if (version.versionId != meta.versionId || version.recordId != meta.recordId ||
                                version.recordKind != meta.recordKind || version.hash() != meta.hash
                            ) throw SyncException(SyncError.INVALID_STORE)
                            version
                        }
                        for (version in versions) {
                            if (version.clock.millis < 0) throw SyncException(SyncError.INVALID_STORE)
                            snapshot.insertOrThrow("versions", null, ContentValues().apply {
                                put("id", uuid(version.versionId)); put("record_kind", version.recordKind.wire)
                                put("record_id", uuid(version.recordId)); put("author", version.author.toByteArray())
                                put("clock_millis", version.clock.millis); put("clock_counter", version.clock.counter.toLong() and 0xffffffffL)
                                put("state", version.state.toByteArray()); put("content_hash", version.contentHash?.toByteArray())
                                put("signature", version.signature.toByteArray()); put("hash", version.hash().toByteArray())
                            })
                        }
                        for (version in versions) {
                            val id = uuid(version.versionId)
                            version.parents.forEach { parent -> snapshot.insertOrThrow("version_parents", null, ContentValues().apply { put("version_id", id); put("parent_id", uuid(parent.versionId)) }) }
                            version.recipients.forEach { key -> snapshot.insertOrThrow("version_recipients", null, ContentValues().apply { put("version_id", id); put("fingerprint", fingerprint(key)) }) }
                            version.attachments.forEach { hash -> snapshot.insertOrThrow("version_attachments", null, ContentValues().apply { put("version_id", id); put("hash", hash.toByteArray()) }) }
                        }
                        index.versions.flatMap { it.blobs }.distinct().forEach { hash ->
                            val blob = view.blob(hash) ?: throw SyncException(SyncError.INVALID_STORE)
                            snapshot.insertOrThrow("blobs", null, ContentValues().apply { put("hash", hash.toByteArray()); put("bytes", blob.toByteArray()) })
                        }
                        for (meta in index.deletions) {
                            val deletion = view.deletion(meta.recordId) ?: throw SyncException(SyncError.INVALID_STORE)
                            if (deletion.recordId != meta.recordId || deletion.recordKind != meta.recordKind ||
                                deletion.hash() != meta.hash
                            ) throw SyncException(SyncError.INVALID_STORE)
                            if (deletion.clock.millis < 0) throw SyncException(SyncError.INVALID_STORE)
                            val id = uuid(deletion.recordId)
                            snapshot.insertOrThrow("deletions", null, ContentValues().apply {
                                put("record_id", id); put("record_kind", deletion.recordKind.wire); put("author", deletion.author.toByteArray())
                                put("clock_millis", deletion.clock.millis); put("clock_counter", deletion.clock.counter.toLong() and 0xffffffffL)
                                put("signature", deletion.signature.toByteArray()); put("hash", deletion.hash().toByteArray())
                            })
                            deletion.recipients.forEach { key -> snapshot.insertOrThrow("deletion_recipients", null, ContentValues().apply { put("record_id", id); put("fingerprint", fingerprint(key)) }) }
                        }
                        source.allSharedRecords().forEach { (peer, record) ->
                            snapshot.insertOrThrow("peer_records", null, ContentValues().apply { put("peer", peer.toByteArray()); put("record_id", uuid(record)) })
                        }
                        source.allIcons().forEach { icons ->
                            snapshot.insertOrThrow("icons", null, ContentValues().apply { put("id", uuid(icons.id)); put("fingerprint", fingerprint(icons.key)); put("message", icons.message.toByteArray()) })
                        }
                        val known = view.statements()
                        for (statement in known.certificates) {
                            snapshot.insertOrThrow("device_certificates", null, ContentValues().apply {
                                put("device_id", statement.device.deviceId.toByteArray()); put("fingerprint", fingerprint(statement.key))
                                put("signing_key", statement.device.signingPublicKey.toByteArray())
                                put("static_key", statement.device.staticPublicKey.toByteArray())
                                put("created_at_millis", statement.createdAtMillis); put("signature", statement.signature.toByteArray())
                            })
                        }
                        for (statement in known.revocations) {
                            snapshot.insertOrThrow("device_revocations", null, ContentValues().apply {
                                put("device_id", statement.device.toByteArray()); put("fingerprint", fingerprint(statement.key))
                                put("created_at_millis", statement.createdAtMillis); put("signature", statement.signature.toByteArray())
                            })
                        }
                        snapshot.insertOrThrow("default_recipients", null, ContentValues().apply { put("fingerprint", defaultFingerprint) })
                        snapshot.setTransactionSuccessful()
                    } finally { snapshot.endTransaction() }
                    snapshot.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        if (!cursor.moveToFirst() || cursor.getString(0) != "ok") throw SyncException(SyncError.INVALID_STORE)
                    }
                    snapshot.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                        if (cursor.moveToFirst()) throw SyncException(SyncError.INVALID_STORE)
                    }
                } finally { snapshot.close() }
            }
            val size = file.length()
            if (size <= 0 || size > MAX_PLAINTEXT - MAGIC.size) throw SyncException(SyncError.LIMIT_EXCEEDED)
            val result = ByteArray(MAGIC.size + size.toInt())
            MAGIC.copyInto(result)
            DataInputStream(file.inputStream()).use { it.readFully(result, MAGIC.size, size.toInt()) }
            return result
        } finally {
            file.delete()
            File(file.path + "-journal").delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
        }
    }
}
