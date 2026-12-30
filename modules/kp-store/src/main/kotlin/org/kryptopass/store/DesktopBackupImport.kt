package org.kryptopass.store

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.Certificate
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.Parent
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SYNC_MAX_BLOB_BYTES
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncPublicIdentity
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.core.Vault
import org.kryptopass.core.VaultCopy

class BackupImportException(val reason: Reason) : Exception("backup:${reason.name}") {
    enum class Reason { NOT_A_BACKUP, DAMAGED, /** It has something of Desktop that this vault cannot keep. */ UNSUPPORTED }
}

/** Reads what a bounded Desktop snapshot holds. It opens no vault and changes none: that is for `planRestore`. */
/** What a backup holds. @param icons the messages with icons, each still encrypted to its key. */
class DesktopBackup(val copy: VaultCopy, val icons: List<KeptIcons>)

object DesktopBackupImport {
    private val MAGIC = "KryptoPass backup 1\u0000".toByteArray(Charsets.US_ASCII)
    private const val MAX_PLAINTEXT = 64 * 1024 * 1024
    private const val MAX_STATE = 256 * 1024
    private const val CHUNK = 48 * 1024
    private val REQUIRED_TABLES = setOf("versions", "version_parents", "version_recipients", "version_attachments", "blobs", "sealed_index", "deletions", "deletion_recipients", "peer_records", "device_certificates", "device_revocations", "icons", "item_links")

    @Synchronized
    fun cleanStaging(context: Context) {
        val directory = stagingDirectory(context)
        val pattern = Regex("restore-[A-Za-z0-9_-]+\\.sqlite(?:-(?:journal|wal|shm))?")
        for (file in directory.listFiles().orEmpty()) {
            if (!pattern.matches(file.name)) continue
            val stat = try { Os.lstat(file.path) } catch (_: Exception) { continue }
            if (stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFREG && stat.st_uid == android.os.Process.myUid()) file.delete()
        }
    }

    private fun stagingDirectory(context: Context): File {
        val directory = File(context.noBackupFilesDir.canonicalFile, "kryptopass-backup-staging")
        if (!directory.exists()) {
            if (!directory.mkdir()) invalid()
            Os.chmod(directory.path, 0x1c0)
        }
        val stat = Os.lstat(directory.path)
        if (directory.canonicalFile != directory.absoluteFile || stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
            stat.st_uid != android.os.Process.myUid() || stat.st_mode and 0x3f != 0) invalid()
        return directory
    }

    @Synchronized
    fun read(context: Context, plaintext: ByteArray, ensureActive: () -> Unit = {}): DesktopBackup {
        ensureActive()
        if (plaintext.size <= MAGIC.size || plaintext.size > MAX_PLAINTEXT || !plaintext.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw BackupImportException(BackupImportException.Reason.NOT_A_BACKUP)
        }
        cleanStaging(context)
        val sourceFile = File.createTempFile("restore-", ".sqlite", stagingDirectory(context))
        Os.chmod(sourceFile.path, 0x180)
        try {
            sourceFile.outputStream().use { output -> output.write(plaintext, MAGIC.size, plaintext.size - MAGIC.size); output.fd.sync() }
            val params = SQLiteDatabase.OpenParams.Builder()
                .setOpenFlags(SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                .setErrorHandler { throw SyncException(SyncError.INVALID_STORE) }
                .setLookasideConfig(0, 0).build()
            val db = SQLiteDatabase.openDatabase(sourceFile, params)
            try {
                db.execSQL("PRAGMA query_only=ON")
                db.execSQL("PRAGMA trusted_schema=OFF")
                fun pragma(name: String): Long = db.rawQuery("PRAGMA $name", null).use { if (!it.moveToFirst()) invalid(); it.getLong(0) }
                if (pragma("application_id") != 0x4b505331L || pragma("user_version") != DesktopBackupSnapshot.DESKTOP_SCHEMA_VERSION.toLong()) invalid()
                val found = HashSet<String>()
                db.rawQuery("SELECT type, name, sql FROM sqlite_master", null).use { c ->
                    while (c.moveToNext()) {
                        ensureActive()
                        val type = c.getString(0)
                        val name = c.getString(1)
                        val sql = if (c.isNull(2)) "" else c.getString(2)
                        if (type == "view" || sql.trimStart().startsWith("CREATE VIRTUAL", ignoreCase = true)) invalid()
                        if (type == "table" && name in REQUIRED_TABLES) found += name
                    }
                }
                if (!found.containsAll(REQUIRED_TABLES)) invalid()
                db.rawQuery("PRAGMA quick_check(1)", null).use { if (!it.moveToFirst() || it.getString(0) != "ok") invalid() }
                db.rawQuery("PRAGMA foreign_key_check", null).use { if (it.moveToFirst()) invalid() }
                fun count(table: String): Long = db.rawQuery("SELECT count(*) FROM $table", null).use { if (!it.moveToFirst()) invalid(); it.getLong(0) }
                // This Desktop-only local object cannot be represented by Android's current vault.
                if (count("item_links") != 0L) {
                    throw BackupImportException(BackupImportException.Reason.UNSUPPORTED)
                }
                fun uuid(raw: String): ByteString {
                    val id = try { UUID.fromString(raw) } catch (_: IllegalArgumentException) { invalid() }
                    if (id.toString() != raw) invalid()
                    return Vault.bytes(id)
                }
                fun blob(c: Cursor, column: Int, length: Int): ByteString {
                    if (c.getType(column) != Cursor.FIELD_TYPE_BLOB) invalid()
                    val data = c.getBlob(column)
                    if (data.size != length) invalid()
                    return data.toByteString()
                }
                fun fp(raw: String): ByteString {
                    if (raw.length !in setOf(40, 64) || raw != raw.uppercase(Locale.ROOT) || !raw.all { it in '0'..'9' || it in 'A'..'F' }) invalid()
                    return raw.decodeHex()
                }
                fun fingerprints(table: String, column: String, id: String): List<ByteString> {
                    val out = ArrayList<ByteString>()
                    db.rawQuery("SELECT fingerprint FROM $table WHERE $column=?", arrayOf(id)).use { c -> while (c.moveToNext()) out += fp(c.getString(0)) }
                    return out.sortedWith(UNSIGNED_BYTES)
                }
                fun links(table: String, column: String, id: String, convert: (Cursor) -> ByteString): List<ByteString> {
                    val out = ArrayList<ByteString>()
                    db.rawQuery("SELECT $column FROM $table WHERE version_id=?", arrayOf(id)).use { c -> while (c.moveToNext()) out += convert(c) }
                    return out.sortedWith(UNSIGNED_BYTES)
                }
                fun parents(id: String): List<Parent> {
                    val out = ArrayList<Parent>()
                    db.rawQuery(
                        "SELECT p.parent_id, v.hash FROM version_parents p JOIN versions v ON v.id = p.parent_id WHERE p.version_id=?",
                        arrayOf(id),
                    ).use { c -> while (c.moveToNext()) out += Parent(uuid(c.getString(0)), blob(c, 1, 32)) }
                    return out.sortedWith(compareBy(UNSIGNED_BYTES) { it.versionId })
                }
                val versions = ArrayList<Version>()
                db.rawQuery("SELECT id, record_kind, record_id, author, clock_millis, clock_counter, substr(state,1,262145), length(state), content_hash, signature, hash FROM versions", null).use { c ->
                    while (c.moveToNext()) {
                        ensureActive()
                        val rawId = c.getString(0)
                        val length = c.getLong(7)
                        if (length !in 1..MAX_STATE.toLong() || c.getType(6) != Cursor.FIELD_TYPE_BLOB) invalid()
                        val state = c.getBlob(6)
                        if (state.size.toLong() != length || c.getLong(4) < 0 || c.getLong(5) !in 0..0xffffffffL) invalid()
                        val version = Version(
                            RecordKind.fromWire(c.getInt(1)) ?: invalid(), uuid(c.getString(2)), uuid(rawId),
                            parents(rawId),
                            blob(c, 3, 32), Clock(c.getLong(4), c.getLong(5).toInt()),
                            fingerprints("version_recipients", "version_id", rawId), state.toByteString(),
                            if (c.isNull(8)) null else blob(c, 8, 32),
                            links("version_attachments", "hash", rawId) { blob(it, 0, 32) }, blob(c, 9, 64),
                        )
                        if (version.hash() != blob(c, 10, 32)) invalid()
                        versions += version
                    }
                }
                val deletions = ArrayList<Deletion>()
                db.rawQuery("SELECT record_id, record_kind, author, clock_millis, clock_counter, signature, hash FROM deletions", null).use { c ->
                    while (c.moveToNext()) {
                        ensureActive()
                        val rawId = c.getString(0)
                        if (c.getLong(3) < 0 || c.getLong(4) !in 0..0xffffffffL) invalid()
                        val deletion = Deletion(RecordKind.fromWire(c.getInt(1)) ?: invalid(), uuid(rawId), blob(c, 2, 32),
                            Clock(c.getLong(3), c.getLong(4).toInt()), fingerprints("deletion_recipients", "record_id", rawId), blob(c, 5, 64))
                        if (deletion.hash() != blob(c, 6, 32)) invalid()
                        deletions += deletion
                    }
                }
                fun whole(table: String, column: String, where: String, length: Long, limit: Int): ByteArray {
                    if (length !in 1..limit.toLong()) invalid()
                    val bytes = ByteArray(length.toInt())
                    var offset = 0
                    while (offset < bytes.size) {
                        val amount = minOf(CHUNK, bytes.size - offset)
                        db.rawQuery("SELECT substr($column,${offset + 1},$amount) FROM $table WHERE $where", null).use { part ->
                            if (!part.moveToFirst()) invalid()
                            val chunk = part.getBlob(0)
                            if (chunk.size != amount) invalid()
                            chunk.copyInto(bytes, offset)
                        }
                        offset += amount
                    }
                    return bytes
                }
                val blobs = LinkedHashMap<ByteString, ByteString>()
                db.rawQuery("SELECT hash, length(bytes), typeof(bytes) FROM blobs", null).use { c ->
                    while (c.moveToNext()) {
                        ensureActive()
                        val hash = blob(c, 0, 32)
                        val length = c.getLong(1)
                        if (c.getString(2) != "blob") invalid()
                        val value = whole("blobs", "bytes", "hash=X'${hash.hex()}'", length, SYNC_MAX_BLOB_BYTES).toByteString()
                        if (blobHash(value) != hash || blobs.put(hash, value) != null) invalid()
                    }
                }
                val icons = ArrayList<KeptIcons>()
                db.rawQuery("SELECT id, fingerprint, length(message), typeof(message) FROM icons", null).use { c ->
                    while (c.moveToNext()) {
                        ensureActive()
                        val id = uuid(c.getString(0))
                        if (c.getString(3) != "blob") invalid()
                        icons += KeptIcons(id, fp(c.getString(1)), whole("icons", "message", "id='${c.getString(0)}'", c.getLong(2), MAX_PLAINTEXT).toByteString())
                    }
                }
                fun signature(c: Cursor, column: Int): ByteString {
                    if (c.getType(column) != Cursor.FIELD_TYPE_BLOB) invalid()
                    return c.getBlob(column).toByteString()
                }
                val certificates = ArrayList<Certificate>()
                db.rawQuery("SELECT device_id, signing_key, static_key, fingerprint, created_at_millis, signature FROM device_certificates", null).use { c ->
                    while (c.moveToNext()) certificates += Certificate(
                        SyncPublicIdentity(blob(c, 0, 32), blob(c, 1, 32), blob(c, 2, 32)), fp(c.getString(3)), c.getLong(4), signature(c, 5),
                    )
                }
                val revocations = ArrayList<Revocation>()
                db.rawQuery("SELECT device_id, fingerprint, created_at_millis, signature FROM device_revocations", null).use { c ->
                    while (c.moveToNext()) revocations += Revocation(blob(c, 0, 32), fp(c.getString(1)), c.getLong(2), signature(c, 3))
                }
                val byId = versions.associateBy { it.versionId }
                for (version in versions) {
                    for (named in version.parents) {
                        val parent = byId[named.versionId] ?: invalid()
                        if (parent.recordId != version.recordId || parent.recordKind != version.recordKind || parent.clock >= version.clock) invalid()
                    }
                    if (version.blobs().any { it !in blobs }) invalid()
                }
                return DesktopBackup(VaultCopy(versions, blobs, Statements(certificates, revocations)), icons)
            } finally { db.close() }
        } catch (failure: BackupImportException) {
            throw failure
        } catch (failure: java.util.concurrent.CancellationException) {
            throw failure
        } catch (_: Exception) {
            throw BackupImportException(BackupImportException.Reason.DAMAGED)
        } finally {
            sourceFile.delete()
            File(sourceFile.path + "-journal").delete()
        }
    }

    private fun invalid(): Nothing = throw SyncException(SyncError.INVALID_STORE)
}
