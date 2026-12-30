package org.kryptopass.peers

import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest

/** Made by a later version. */
internal class TrustNewer : Exception("trust_newer")

/** The tables. Version 2 adds who is leaving, and a list only passes to it when the first one is forgotten. */
internal object TrustSchema {
    const val MAX_PEERS = 1024
    private const val APPLICATION_ID = 0x4b50544cL
    private const val FIRST = 1L
    private const val WITH_LEAVING = 2L
    private const val OWNER = "local_device_id"
    private val COLUMNS = mapOf(
        "store_meta" to listOf("key", "value"),
        "trusted_peers" to listOf("device_id", "signing_public_key", "static_public_key", "revoked"),
    )
    private val LEAVING_COLUMNS = listOf("device_id")

    /** What a creation that was cut leaves: Android makes the file before our transaction. Nobody was ever trusted in it. */
    fun neverMade(database: SQLiteDatabase): Boolean =
        number(database, "user_version") == 0L && tables(database).none { it in COLUMNS || it == "leaving" }

    fun create(database: SQLiteDatabase, own: ByteArray) = transaction(database) {
        database.execSQL("PRAGMA application_id=$APPLICATION_ID")
        database.execSQL("PRAGMA user_version=$FIRST")
        database.execSQL("CREATE TABLE store_meta (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
        database.execSQL(
            "CREATE TABLE trusted_peers (" +
                "device_id BLOB PRIMARY KEY NOT NULL CHECK(length(device_id) = 32), " +
                "signing_public_key BLOB NOT NULL CHECK(length(signing_public_key) = 32), " +
                "static_public_key BLOB NOT NULL CHECK(length(static_public_key) = 32), " +
                "revoked INTEGER NOT NULL CHECK(revoked IN (0, 1)))",
        )
        database.execSQL("CREATE INDEX trusted_peers_active ON trusted_peers(revoked, device_id)")
        database.execSQL("INSERT INTO store_meta(key, value) VALUES('$OWNER', ?)", arrayOf(own))
    }

    fun validate(database: SQLiteDatabase, own: ByteArray) {
        if (number(database, "application_id") != APPLICATION_ID) throw TrustDamaged()
        val version = number(database, "user_version")
        if (version > WITH_LEAVING) throw TrustNewer()
        if (version != FIRST && version != WITH_LEAVING) throw TrustDamaged()
        val journal = database.rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0) else "" }
        if (!journal.equals("delete", ignoreCase = true)) throw TrustDamaged()
        val expected = if (version == FIRST) COLUMNS else COLUMNS + ("leaving" to LEAVING_COLUMNS)
        if (tables(database) != expected.keys) throw TrustDamaged()
        for ((table, columns) in expected) {
            val there = database.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            if (there != columns) throw TrustDamaged()
        }
        database.rawQuery("SELECT value FROM store_meta WHERE key = '$OWNER'", null).use { cursor ->
            if (!cursor.moveToFirst() || !MessageDigest.isEqual(cursor.getBlob(0), own) || cursor.moveToNext()) throw TrustDamaged()
        }
        if (count(database) > MAX_PEERS) throw TrustDamaged()
    }

    fun hasLeaving(database: SQLiteDatabase): Boolean = number(database, "user_version") >= WITH_LEAVING

    /** Inside the transaction of the caller. */
    fun addLeaving(database: SQLiteDatabase) {
        if (hasLeaving(database)) return
        database.execSQL("CREATE TABLE leaving (device_id BLOB PRIMARY KEY NOT NULL CHECK(length(device_id) = 32))")
        database.execSQL("PRAGMA user_version=$WITH_LEAVING")
    }

    fun count(database: SQLiteDatabase): Long = database.rawQuery("SELECT COUNT(*) FROM trusted_peers", null)
        .use { if (it.moveToFirst()) it.getLong(0) else throw TrustDamaged() }

    fun <T> transaction(database: SQLiteDatabase, work: () -> T): T {
        database.beginTransaction()
        try {
            return work().also { database.setTransactionSuccessful() }
        } finally {
            database.endTransaction()
        }
    }

    // Android owns android_metadata.
    private fun tables(database: SQLiteDatabase): Set<String> = database.rawQuery(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'", null,
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun number(database: SQLiteDatabase, pragma: String): Long =
        database.rawQuery("PRAGMA $pragma", null).use { if (it.moveToFirst()) it.getLong(0) else throw TrustDamaged() }
}
