package org.kryptopass.peers

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Who is trusted, or why that cannot be said. Only [Known] gives anybody; with the rest nothing is trusted or erased. */
sealed interface Trusted {
    /** @param leaving no longer trusted, with something still to clean. */
    class Known(val peers: List<PublicIdentity>, val leaving: Set<ByteString>) : Trusted
    data object Damaged : Trusted
    data object Newer : Trusted
    /** The disk does not answer. It may in a while. */
    data object Unavailable : Trusted
}

class TrustStoreException : IllegalStateException("trust_store_unavailable") {
    override fun toString(): String = "TrustStoreException([redacted])"
}

/**
 * The only owner of who is trusted, on disk and bound to the identity of this phone. One in the process. It looks at the
 * disk at every question, and it blocks: not for the main thread.
 */
class TrustStore(file: File) {
    private val disk = TrustFile(file)

    /** There is a list: with no identity, somebody trusted another one. @throws IOException */
    @Synchronized
    fun exists(): Boolean = try {
        disk.present() && disk.connect(create = false).use { !TrustSchema.neverMade(it) }
    } catch (_: TrustDamaged) {
        true
    } catch (_: SQLiteDatabaseCorruptException) {
        true
    } catch (failure: Exception) {
        log("exists", failure)
        throw IOException("trust_unreadable")
    }

    /** A missing list is made again, empty: it trusts nobody. */
    @Synchronized
    fun open(own: ByteArray): Trusted = try {
        checkNotNull(withList(own, create = true) { known(it) })
    } catch (failure: Exception) {
        log("open", failure)
        when (failure) {
            is TrustDamaged, is SQLiteDatabaseCorruptException -> Trusted.Damaged
            is TrustNewer -> Trusted.Newer
            else -> Trusted.Unavailable
        }
    }

    /** In one transaction: not trusted, and noted as leaving. Of one already leaving, or never linked, nothing. @throws TrustStoreException */
    fun leave(own: ByteArray, peer: ByteString) {
        guarded("leave") {
            withList(own, create = false) { database ->
                TrustSchema.transaction(database) {
                    val linked = database.compileStatement("SELECT COUNT(*) FROM trusted_peers WHERE device_id = ? AND revoked = 0")
                        .use { it.bindBlob(1, peer.toByteArray()); it.simpleQueryForLong() } > 0
                    if (linked) {
                        TrustSchema.addLeaving(database)
                        database.execSQL("DELETE FROM trusted_peers WHERE device_id = ? AND revoked = 0", arrayOf(peer.toByteArray()))
                        database.execSQL("INSERT OR IGNORE INTO leaving(device_id) VALUES(?)", arrayOf(peer.toByteArray()))
                    }
                }
            }
        }
    }

    /** Everything of it is clean. @throws TrustStoreException */
    fun left(own: ByteArray, peer: ByteString) {
        guarded("left") {
            withList(own, create = false) { database ->
                if (TrustSchema.hasLeaving(database)) {
                    database.execSQL("DELETE FROM leaving WHERE device_id = ?", arrayOf(peer.toByteArray()))
                }
            }
        }
    }

    /** What the core asks. Committing one that is leaving, or whose keys changed, throws. */
    fun of(own: ByteArray): TrustRepository {
        val local = own.copyOf()
        return object : TrustRepository {
            override fun localDeviceId(): ByteArray = local.copyOf()

            override fun lookupTrustedPeer(deviceId: ByteArray): PublicIdentity? = guarded("lookup") {
                withList(local, create = false) { find(it, deviceId) }
            }

            override fun commitTrustedPeer(peer: PublicIdentity) {
                guarded("commit") { checkNotNull(withList(local, create = true) { commit(it, peer) }) }
            }
        }
    }

    private fun <T> guarded(step: String, work: () -> T): T = synchronized(this) {
        try {
            work()
        } catch (failure: Exception) {
            log(step, failure)
            throw TrustStoreException()
        }
    }

    /** Opens, checks and closes. Null, and [work] not run, if there is no list and it is not to be made. */
    private fun <T : Any> withList(own: ByteArray, create: Boolean, work: (SQLiteDatabase) -> T?): T? {
        val present = disk.present()
        if (!present) {
            if (!create) return null
            disk.prepare()
        }
        return disk.connect(create).use { database ->
            if (TrustSchema.neverMade(database)) {
                if (!create) return@use null
                // Before anything is in it.
                disk.restrict()
                TrustSchema.create(database, own)
            }
            disk.check()
            TrustSchema.validate(database, own)
            work(database)
        }
    }

    private fun known(database: SQLiteDatabase): Trusted.Known {
        val peers = database.rawQuery(
            "SELECT device_id, signing_public_key, static_public_key FROM trusted_peers WHERE revoked = 0 ORDER BY device_id", null,
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(identity(cursor.getBlob(0), cursor.getBlob(1), cursor.getBlob(2))) }
        }
        val leaving = if (!TrustSchema.hasLeaving(database)) emptySet() else
            database.rawQuery("SELECT device_id FROM leaving", null).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getBlob(0).toByteString()) }
            }
        return Trusted.Known(peers, leaving)
    }

    private fun find(database: SQLiteDatabase, deviceId: ByteArray): PublicIdentity? = database.rawQuery(
        "SELECT signing_public_key, static_public_key FROM trusted_peers WHERE hex(device_id) = ? AND revoked = 0",
        arrayOf(deviceId.toByteString().hex().uppercase()),
    ).use { cursor -> if (cursor.moveToFirst()) identity(deviceId, cursor.getBlob(0), cursor.getBlob(1)) else null }

    private fun commit(database: SQLiteDatabase, peer: PublicIdentity) = TrustSchema.transaction(database) {
        val id = peer.deviceId()
        val signing = peer.signingPublicKey()
        val static = peer.staticPublicKey()
        identity(id, signing, static)
        val hex = id.toByteString().hex().uppercase()
        if (TrustSchema.hasLeaving(database)) {
            database.rawQuery("SELECT 1 FROM leaving WHERE hex(device_id) = ?", arrayOf(hex))
                .use { check(!it.moveToFirst()) { "trust_peer_leaving" } }
        }
        val there = database.rawQuery(
            "SELECT signing_public_key, static_public_key, revoked FROM trusted_peers WHERE hex(device_id) = ?", arrayOf(hex),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use false
            check(cursor.getInt(2) == 0 && cursor.getBlob(0).contentEquals(signing) && cursor.getBlob(1).contentEquals(static)) {
                "trust_peer_changed"
            }
            true
        }
        if (!there) {
            check(TrustSchema.count(database) < TrustSchema.MAX_PEERS) { "trust_full" }
            val values = ContentValues().apply {
                put("device_id", id)
                put("signing_public_key", signing)
                put("static_public_key", static)
                put("revoked", 0)
            }
            database.insertOrThrow("trusted_peers", null, values)
        }
    }

    /** Checked every time it leaves the disk or goes to it: the id is the one of its key. */
    private fun identity(id: ByteArray, signing: ByteArray, static: ByteArray): PublicIdentity = try {
        PublicIdentity(id, signing, static).also {
            it.validate()
            if (!MessageDigest.isEqual(DeviceIds.forSigningKey(signing), id)) throw TrustDamaged()
        }
    } catch (failure: TrustDamaged) {
        throw failure
    } catch (_: Exception) {
        throw TrustDamaged()
    }

    private fun log(step: String, failure: Exception) {
        Log.w("KryptoPassPairing", "Trust storage failed step=$step reason=${failure.javaClass.simpleName}")
    }
}
