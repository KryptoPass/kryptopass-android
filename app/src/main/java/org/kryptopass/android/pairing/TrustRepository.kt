package org.kryptopass.android.pairing

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Collections
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.security.ProfileId
import org.kryptopass.core.protocol.PairingCrypto
import org.kryptopass.peers.PublicIdentity
import org.kryptopass.peers.TrustRepository

/** Durable, profile-bound trust for the explicitly labelled debug pairing identity. */
class TrustRepository(
    context: Context,
    private val profileId: ProfileId,
    localDeviceId: ByteArray,
) : TrustRepository {
    private var storageStep = "open"
    private val appContext = context.applicationContext
    private val directory = File(appContext.noBackupFilesDir, DIRECTORY_NAME)
    private val expectedLocalDeviceId = localDeviceId.copyOf()

    init {
        require(expectedLocalDeviceId.size == DEVICE_ID_BYTES && expectedLocalDeviceId.any { it != 0.toByte() })
    }

    override fun localDeviceId(): ByteArray = synchronized(LOCK) { expectedLocalDeviceId.copyOf() }

    /** Checks local persistence before a handshake; this creates no trusted peer. */
    fun prepare() = synchronized(LOCK) {
        try {
            openOrCreateValidated(databaseFile()).close()
        } catch (error: Exception) {
            android.util.Log.w("KryptoPassPairing", "Trust storage: $storageStep (${error.javaClass.simpleName})")
            throw TrustStoreException()
        }
    }

    /**
     * Validates the trust store of an existing identity. If the database file is missing, it is
     * recreated empty: an empty store trusts no device, so this never grants access, and every
     * peer must pair again with the SAS. Orphan sidecars of a missing database are discarded.
     */
    fun validateOrRecreateMissing() = synchronized(LOCK) {
        val file = databaseFile()
        if (!file.exists()) {
            val orphans = listOf("-wal", "-shm", "-journal").map { File(file.path + it) }.filter { it.exists() }
            android.util.Log.w(
                "KryptoPassPairing",
                "Trust store missing for existing identity; recreating empty orphanSidecars=${orphans.size}",
            )
            if (orphans.any { !it.delete() }) {
                android.util.Log.w("KryptoPassPairing", "Trust store recreate failed step=delete-sidecars")
                throw TrustStoreException()
            }
            prepare()
            android.util.Log.i("KryptoPassPairing", "Trust store recreated empty")
            return@synchronized
        }
        validateExistingProfile()
    }

    /** Opens and validates an existing profile database without creating or repairing it. */
    fun validateExistingProfile() = synchronized(LOCK) {
        try {
            openExistingValidated(databaseFile()).close()
        } catch (error: Exception) {
            val file = databaseFile()
            android.util.Log.w(
                "KryptoPassPairing",
                "Trust validation failed step=$storageStep exists=${file.exists()} sidecar=${sidecarExists(file)} " +
                    "(${error.javaClass.simpleName})",
            )
            throw TrustStoreException()
        }
    }

    override fun lookupTrustedPeer(deviceId: ByteArray): PublicIdentity? = synchronized(LOCK) {
        requireValidDeviceId(deviceId)
        val file = databaseFile()
        if (!file.exists()) {
            if (sidecarExists(file)) throw TrustStoreException()
            return@synchronized null
        }
        val database = openExistingValidated(file)
        try {
            database.rawQuery(
                "SELECT signing_public_key, static_public_key FROM trusted_peers " +
                    "WHERE hex(device_id) = ? AND revoked = 0",
                arrayOf(deviceId.toHex().uppercase()),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@synchronized null
                val signing = cursor.getBlob(0)
                val static = cursor.getBlob(1)
                try {
                    validateIdentity(deviceId, signing, static)
                    PublicIdentity(deviceId, signing, static)
                } finally {
                    signing.fill(0)
                    static.fill(0)
                }
            }
        } catch (_: Exception) {
            throw TrustStoreException()
        } finally {
            database.close()
        }
    }

    /** Returns the complete, cryptographically revalidated authorized-peer list, bounded by the store limit. */
    fun listAuthorizedPeers(): List<PublicIdentity> = synchronized(LOCK) {
        val file = databaseFile()
        if (!file.exists()) {
            if (sidecarExists(file)) throw TrustStoreException()
            return@synchronized emptyList()
        }
        val database = openExistingValidated(file)
        val peers = ArrayList<PublicIdentity>()
        val seenIds = HashSet<String>()
        try {
            database.rawQuery(
                "SELECT device_id, signing_public_key, static_public_key FROM trusted_peers " +
                    "WHERE revoked = 0 ORDER BY device_id LIMIT ${MAX_TRUSTED_PEERS + 1}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    if (peers.size >= MAX_TRUSTED_PEERS) throw TrustStoreException()
                    val deviceId = cursor.getBlob(0)
                    val signing = cursor.getBlob(1)
                    val static = cursor.getBlob(2)
                    try {
                        requireValidDeviceId(deviceId)
                        validateIdentity(deviceId, signing, static)
                        if (!seenIds.add(deviceId.toHex())) throw TrustStoreException()
                        val identity = PublicIdentity(deviceId, signing, static)
                        identity.validate()
                        peers += identity
                    } finally {
                        deviceId.fill(0)
                        signing.fill(0)
                        static.fill(0)
                    }
                }
            }
            Collections.unmodifiableList(ArrayList(peers))
        } catch (_: Exception) {
            throw TrustStoreException()
        } finally {
            database.close()
            seenIds.clear()
        }
    }

    /** Removes only an active peer authorization; revoked rows remain as tombstones. */
    fun forgetAuthorizedPeer(deviceId: ByteArray) = synchronized(LOCK) {
        requireValidDeviceId(deviceId)
        val file = databaseFile()
        if (!file.exists()) throw TrustStoreException()
        val database = openExistingWritableValidated(file)
        try {
            database.beginTransaction()
            try {
                val statement = database.compileStatement(
                    "DELETE FROM trusted_peers WHERE device_id = ? AND revoked = 0",
                )
                val removed = statement.use {
                    it.bindBlob(1, deviceId)
                    it.executeUpdateDelete()
                }
                if (removed != 1) throw TrustStoreException()
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        } catch (_: Exception) {
            throw TrustStoreException()
        } finally {
            database.close()
        }
    }

    /** Deletes only this debug pairing profile's strict trust database. */
    fun resetPairingTrustProfile() {
        resetDebugProfile(appContext, profileId)
    }

    override fun commitTrustedPeer(peer: PublicIdentity) = synchronized(LOCK) {
        val peerId = peer.deviceId()
        val signingKey = peer.signingPublicKey()
        val staticKey = peer.staticPublicKey()
        try {
            requireValidDeviceId(peerId)
            validateIdentity(peerId, signingKey, staticKey)
            val file = databaseFile()
            val database = openOrCreateValidated(file)
            try {
                database.beginTransaction()
                try {
                    val existing = database.rawQuery(
                        "SELECT signing_public_key, static_public_key, revoked FROM trusted_peers " +
                            "WHERE hex(device_id) = ?",
                        arrayOf(peerId.toHex().uppercase()),
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) null else {
                            val signing = cursor.getBlob(0)
                            val static = cursor.getBlob(1)
                            val revoked = cursor.getInt(2) != 0
                            try {
                                if (revoked || !signing.contentEquals(signingKey) || !static.contentEquals(staticKey)) {
                                    throw TrustStoreException()
                                }
                            } finally {
                                signing.fill(0)
                                static.fill(0)
                            }
                            true
                        }
                    }
                    if (existing == true) {
                        database.setTransactionSuccessful()
                        return@synchronized
                    }
                    val count = database.rawQuery("SELECT COUNT(*) FROM trusted_peers", null).use { cursor ->
                        if (!cursor.moveToFirst()) throw TrustStoreException()
                        cursor.getLong(0)
                    }
                    if (count >= MAX_TRUSTED_PEERS) throw TrustStoreException()
                    val values = ContentValues().apply {
                        put("device_id", peerId)
                        put("signing_public_key", signingKey)
                        put("static_public_key", staticKey)
                        put("revoked", 0)
                    }
                    if (database.insertOrThrow("trusted_peers", null, values) == -1L) {
                        throw TrustStoreException()
                    }
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            } finally {
                database.close()
            }
        } finally {
            peerId.fill(0)
            signingKey.fill(0)
            staticKey.fill(0)
        }
    }

    private fun openOrCreateValidated(file: File): SQLiteDatabase {
        ensureDirectory()
        if (file.exists()) {
            validateFilesystemRecord(file)
            openExistingValidated(file).close()
            val database = openDatabase(file, writable = true)
            try {
                validateDatabase(database)
                setDatabasePermissions(file)
                return database
            } catch (_: Exception) {
                database.close()
                throw TrustStoreException()
            }
        }
        if (sidecarExists(file)) throw TrustStoreException()
        val database = openDatabase(file, writable = true, create = true)
        try {
            storageStep = "begin-schema"
            database.beginTransaction()
            try {
                storageStep = "application-id"
                database.execSQL("PRAGMA application_id=$APPLICATION_ID")
                storageStep = "schema-version"
                database.execSQL("PRAGMA user_version=$SCHEMA_VERSION")
                storageStep = "create-meta"
                database.execSQL(
                    "CREATE TABLE store_meta (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)",
                )
                storageStep = "create-peers"
                database.execSQL(
                    "CREATE TABLE trusted_peers (" +
                        "device_id BLOB PRIMARY KEY NOT NULL CHECK(length(device_id) = 32), " +
                        "signing_public_key BLOB NOT NULL CHECK(length(signing_public_key) = 32), " +
                        "static_public_key BLOB NOT NULL CHECK(length(static_public_key) = 32), " +
                        "revoked INTEGER NOT NULL CHECK(revoked IN (0, 1)))",
                )
                storageStep = "create-index"
                database.execSQL("CREATE INDEX trusted_peers_active ON trusted_peers(revoked, device_id)")
                storageStep = "bind-local-identity"
                database.execSQL("INSERT INTO store_meta(key, value) VALUES('local_device_id', ?)", arrayOf(expectedLocalDeviceId))
                storageStep = "validate-schema"
                validateDatabase(database)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            storageStep = "permissions"
            setDatabasePermissions(file)
            storageStep = "validate-committed-schema"
            validateDatabase(database)
            return database
        } catch (_: Exception) {
            database.close()
            throw TrustStoreException()
        }
    }

    private fun openExistingValidated(file: File): SQLiteDatabase {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw TrustStoreException()
        validateFilesystemRecord(file)
        val database = openDatabase(file, writable = false)
        try {
            validateDatabase(database)
            return database
        } catch (_: Exception) {
            database.close()
            throw TrustStoreException()
        }
    }

    private fun openExistingWritableValidated(file: File): SQLiteDatabase {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw TrustStoreException()
        validateFilesystemRecord(file)
        val database = openDatabase(file, writable = true)
        try {
            validateDatabase(database)
            setDatabasePermissions(file)
            return database
        } catch (_: Exception) {
            database.close()
            throw TrustStoreException()
        }
    }

    private fun validateDatabase(database: SQLiteDatabase) {
        storageStep = "validate-application-id"
        val appId = pragmaLong(database, "application_id")
        if (appId != APPLICATION_ID.toLong()) throw TrustStoreException()
        storageStep = "validate-schema-version"
        val version = pragmaLong(database, "user_version")
        if (version != SCHEMA_VERSION.toLong()) throw TrustStoreException()
        storageStep = "validate-journal"
        val journalMode = database.rawQuery("PRAGMA journal_mode", null).use { cursor ->
            if (!cursor.moveToFirst()) throw TrustStoreException()
            cursor.getString(0)
        }
        if (!journalMode.equals("delete", ignoreCase = true)) {
            throw TrustStoreException()
        }
        val tables = mutableSetOf<String>()
        storageStep = "validate-tables"
        // Android owns android_metadata; only the application tables form our trust schema.
        database.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        if (tables != setOf("store_meta", "trusted_peers")) throw TrustStoreException()
        storageStep = "validate-columns"
        validateColumns(database, "store_meta", listOf("key", "value"))
        validateColumns(database, "trusted_peers", listOf("device_id", "signing_public_key", "static_public_key", "revoked"))

        storageStep = "validate-local-binding"
        val bindings = database.rawQuery("SELECT value FROM store_meta WHERE key = 'local_device_id'", null).use { cursor ->
            if (!cursor.moveToFirst()) throw TrustStoreException()
            val value = cursor.getBlob(0)
            val hasDuplicate = cursor.moveToNext()
            if (hasDuplicate) {
                value.fill(0)
                throw TrustStoreException()
            }
            value
        }
        try {
            if (bindings.size != DEVICE_ID_BYTES || !MessageDigest.isEqual(bindings, expectedLocalDeviceId)) {
                throw TrustStoreException()
            }
        } finally {
            bindings.fill(0)
        }
        storageStep = "validate-peer-count"
        val count = database.rawQuery("SELECT COUNT(*) FROM trusted_peers", null).use { cursor ->
            if (!cursor.moveToFirst()) throw TrustStoreException()
            cursor.getLong(0)
        }
        if (count !in 0..MAX_TRUSTED_PEERS) throw TrustStoreException()
    }

    private fun validateColumns(database: SQLiteDatabase, table: String, expected: List<String>) {
        val actual = mutableListOf<String>()
        database.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) actual += cursor.getString(1)
        }
        if (actual != expected) throw TrustStoreException()
    }

    private fun openDatabase(file: File, writable: Boolean, create: Boolean = false): SQLiteDatabase {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw TrustStoreException()
        storageStep = if (writable) "open-writable" else "open-readonly"
        var flags = if (writable) SQLiteDatabase.OPEN_READWRITE else SQLiteDatabase.OPEN_READONLY
        if (create) flags = flags or SQLiteDatabase.CREATE_IF_NECESSARY
        // OpenParams reapplies the policy on every connection, including reopen. A one-off
        // journal_mode PRAGMA is replaced by Android's default when a writer is reopened.
        val parameters = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(flags)
            .setJournalMode("DELETE")
            .setSynchronousMode("FULL")
            .setErrorHandler { throw TrustStoreException() }
            .build()
        return SQLiteDatabase.openDatabase(file, parameters)
    }

    private fun pragmaLong(database: SQLiteDatabase, name: String): Long =
        database.rawQuery("PRAGMA $name", null).use { cursor ->
            if (!cursor.moveToFirst()) throw TrustStoreException()
            cursor.getLong(0)
        }

    private fun validateFilesystemRecord(file: File) {
        storageStep = "validate-filesystem"
        validateDirectory()
        val stat = checkedRegularFile(file) ?: throw TrustStoreException()
        if (stat.st_size !in MIN_DATABASE_BYTES.toLong()..MAX_DATABASE_BYTES.toLong()) {
            throw TrustStoreException()
        }
        if (sidecarExists(file)) throw TrustStoreException()
        FileInputStream(file).use { input ->
            val header = ByteArray(SQLITE_HEADER_SIZE)
            try {
                var offset = 0
                while (offset < header.size) {
                    val count = input.read(header, offset, header.size - offset)
                    if (count < 0) throw TrustStoreException()
                    offset += count
                }
                if (!header.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC) ||
                    header[18] != 1.toByte() || header[19] != 1.toByte()
                ) {
                    throw TrustStoreException()
                }
            } finally {
                header.fill(0)
            }
        }
    }

    private fun setDatabasePermissions(file: File) {
        Os.chmod(file.path, FILE_MODE)
        if (checkedRegularFile(file) == null) throw TrustStoreException()
    }

    private fun ensureDirectory() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw TrustStoreException()
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) throw TrustStoreException()
        validateDirectory()
        Os.chmod(directory.path, DIRECTORY_MODE)
    }

    private fun validateDirectory() {
        val stat = Os.lstat(directory.path)
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR || stat.st_uid != Process.myUid()) {
            throw TrustStoreException()
        }
    }

    private fun checkedRegularFile(file: File): android.system.StructStat? {
        val stat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw error
        }
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
            stat.st_uid != Process.myUid() ||
            stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
            stat.st_mode and PERMISSION_MASK and OWNER_RW_PERMISSIONS != OWNER_RW_PERMISSIONS
        ) {
            throw TrustStoreException()
        }
        return stat
    }

    private fun sidecarExists(file: File): Boolean =
        File(file.path + "-wal").exists() || File(file.path + "-shm").exists() || File(file.path + "-journal").exists()

    private fun databaseFile(): File = databaseFile(appContext, profileId)

    companion object {
        private const val DIRECTORY_NAME = "peers-v1"
        private const val APPLICATION_ID = 0x4b50544c
        private const val SCHEMA_VERSION = 1
        private const val DEVICE_ID_BYTES = 32
        private const val MAX_TRUSTED_PEERS = 1024
        private const val MIN_DATABASE_BYTES = 100
        private const val MAX_DATABASE_BYTES = 4 * 1024 * 1024
        private const val SQLITE_HEADER_SIZE = 100
        private const val DIRECTORY_MODE = 0x1c0 // 0700
        private const val FILE_MODE = 0x180 // 0600
        private const val PERMISSION_MASK = 0x1ff
        private const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        private const val OWNER_RW_PERMISSIONS = 0x180
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        private val FILE_DOMAIN = "org.kryptopass.android.debug-trust.v1\u0000".toByteArray(Charsets.US_ASCII)
        private val LOCK = Any()

        /** Removes the emulator pairing profile's trust database and sidecars without opening SQLite. */
        fun resetDebugProfile(context: Context, profileId: ProfileId) {
            validateDebugProfileReset(context, profileId)
            synchronized(LOCK) {
                val directory = File(context.applicationContext.noBackupFilesDir, DIRECTORY_NAME)
                try {
                    if (!directory.exists()) return@synchronized

                    val database = databaseFile(context.applicationContext, profileId)
                    val files = listOf(
                        database,
                        File(database.path + "-wal"),
                        File(database.path + "-shm"),
                        File(database.path + "-journal"),
                    )
                    files.forEach { checkedResetFile(directory, it) }
                    files.drop(1).plus(files.first()).forEach { file ->
                        if (checkedResetFile(directory, file) != null && !file.delete()) {
                            throw TrustStoreException()
                        }
                    }
                    if (files.any { checkedResetFile(directory, it) != null }) {
                        throw TrustStoreException()
                    }
                } catch (error: TrustStoreException) {
                    throw error
                } catch (_: Exception) {
                    throw TrustStoreException()
                }
            }
        }

        /** Checks fixed trust-profile paths without deleting or opening SQLite. */
        fun validateDebugProfileReset(context: Context, profileId: ProfileId) {
            if (profileId.value != PairingIdentityStore.DEVICE_PROFILE_NAME) {
                throw TrustStoreException()
            }
            synchronized(LOCK) {
                val directory = File(context.applicationContext.noBackupFilesDir, DIRECTORY_NAME)
                try {
                    val directoryPresent = try {
                        Os.lstat(directory.path)
                        validateDirectory(directory)
                        true
                    } catch (error: ErrnoException) {
                        if (error.errno == OsConstants.ENOENT) false else throw error
                    }
                    if (!directoryPresent) return@synchronized
                    val database = databaseFile(context.applicationContext, profileId)
                    listOf(
                        database,
                        File(database.path + "-wal"),
                        File(database.path + "-shm"),
                        File(database.path + "-journal"),
                    ).forEach { checkedResetFile(directory, it) }
                } catch (error: TrustStoreException) {
                    throw error
                } catch (_: Exception) {
                    throw TrustStoreException()
                }
            }
        }

        /**
         * Allows first-pairing profile creation only when its fixed trust DB and
         * SQLite sidecars are all absent. This performs no creation or deletion.
         */
        fun validateNewProfileCreation(context: Context, profileId: ProfileId) {
            if (profileId.value != PairingIdentityStore.DEVICE_PROFILE_NAME) {
                throw TrustStoreException()
            }
            synchronized(LOCK) {
                val appContext = context.applicationContext
                val directory = File(appContext.noBackupFilesDir, DIRECTORY_NAME)
                try {
                    val directoryPresent = try {
                        val stat = Os.lstat(directory.path)
                        validateDirectory(directory)
                        if (stat.st_mode and PERMISSION_MASK != DIRECTORY_MODE) {
                            throw TrustStoreException()
                        }
                        true
                    } catch (error: ErrnoException) {
                        if (error.errno == OsConstants.ENOENT) false else throw error
                    }
                    if (!directoryPresent) return@synchronized

                    val database = databaseFile(appContext, profileId)
                    val files = listOf(
                        database,
                        File(database.path + "-wal"),
                        File(database.path + "-shm"),
                        File(database.path + "-journal"),
                    )
                    files.forEach { file ->
                        if (checkedResetFile(directory, file) != null) {
                            throw TrustStoreException()
                        }
                    }
                } catch (error: TrustStoreException) {
                    throw error
                } catch (_: Exception) {
                    throw TrustStoreException()
                }
            }
        }

        private fun databaseFile(context: Context, profileId: ProfileId): File {
            val profile = profileId.canonicalBytes()
            val digest = try {
                MessageDigest.getInstance("SHA-256").apply {
                    update(FILE_DOMAIN)
                    update(profile)
                }.digest()
            } finally {
                profile.fill(0)
            }
            return try {
                File(
                    File(context.applicationContext.noBackupFilesDir, DIRECTORY_NAME),
                    "trust-${digest.joinToString(separator = "") { "%02x".format(it) }}.sqlite3",
                )
            } finally {
                digest.fill(0)
            }
        }

        private fun validateDirectory(directory: File) {
            val stat = Os.lstat(directory.path)
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                stat.st_uid != Process.myUid()
            ) {
                throw TrustStoreException()
            }
        }

        private fun checkedResetFile(directory: File, file: File): android.system.StructStat? {
            val stat = try {
                Os.lstat(file.path)
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) return null
                throw error
            }
            val parent = Os.lstat(directory.path)
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                stat.st_uid != Process.myUid() ||
                stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
                stat.st_mode and PERMISSION_MASK and OWNER_RW_PERMISSIONS != OWNER_RW_PERMISSIONS ||
                stat.st_size !in 0..MAX_DATABASE_BYTES.toLong() ||
                parent.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                parent.st_uid != Process.myUid()
            ) {
                throw TrustStoreException()
            }
            return stat
        }

        /** Instrumented-test cleanup; it cannot target the normal emulator profile. */
        fun resetInstrumentedTest(context: Context, profileId: ProfileId): Boolean {
            if (!BuildConfig.DEBUG || !profileId.value.startsWith(PairingIdentityStore.TEST_PROFILE_PREFIX)) {
                return false
            }
            return synchronized(LOCK) {
                val directory = File(context.applicationContext.noBackupFilesDir, DIRECTORY_NAME)
                try {
                    if (!directory.exists()) return@synchronized true
                    val directoryStat = Os.lstat(directory.path)
                    if (directoryStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
                        directoryStat.st_uid != Process.myUid()
                    ) return@synchronized false
                    val file = databaseFile(context.applicationContext, profileId)
                    listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))
                        .forEach { candidate ->
                            try {
                                val stat = Os.lstat(candidate.path)
                                if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                                    stat.st_uid != Process.myUid()
                                ) return@synchronized false
                            } catch (error: ErrnoException) {
                                if (error.errno != OsConstants.ENOENT) return@synchronized false
                            }
                        }
                    listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))
                        .forEach { if (it.exists() && !it.delete()) return@synchronized false }
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    private fun validateIdentity(deviceId: ByteArray, signingKey: ByteArray, staticKey: ByteArray) {
        if (deviceId.size != DEVICE_ID_BYTES || signingKey.size != DEVICE_ID_BYTES || staticKey.size != DEVICE_ID_BYTES) {
            throw TrustStoreException()
        }
        val calculated = PairingCrypto.deviceId(signingKey)
        try {
            if (!MessageDigest.isEqual(deviceId, calculated)) throw TrustStoreException()
        } finally {
            calculated.fill(0)
        }
    }

    private fun requireValidDeviceId(deviceId: ByteArray) {
        if (deviceId.size != DEVICE_ID_BYTES || deviceId.all { it == 0.toByte() }) throw TrustStoreException()
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { "%02x".format(it) }

    override fun toString(): String = "TrustRepository(profile=[redacted])"

}

/** Redacted failure for corrupt, foreign, mismatched, or unavailable debug trust storage. */
class TrustStoreException : IllegalStateException("Debug trust storage unavailable") {
    override fun toString(): String = "TrustStoreException([redacted])"
}

