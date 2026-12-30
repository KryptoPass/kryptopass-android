package org.kryptopass.store

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.kryptopass.sync.Certificate
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncPublicIdentity

/**
 * Certificates and revocations. It takes no turn and opens no transaction: [AndroidVaultStore] uses it inside its own, and
 * [SqliteVaultPlace] too, over a database that it opened, to read the revocations and to put them in a new vault.
 */
internal class StatementTables(private val rows: Rows) {
    fun all(): Statements {
        val certificates = ArrayList<Certificate>()
        rows.each(
            "SELECT device_id, signing_key, static_key, fingerprint, created_at_millis, signature " +
                "FROM device_certificates ORDER BY device_id, fingerprint",
        ) {
            certificates += Certificate(
                SyncPublicIdentity(blob(0), blob(1), blob(2)), blob(3), getLong(4), blob(5),
            )
        }
        return Statements(certificates, revocations())
    }

    fun revocations(): List<Revocation> {
        val found = ArrayList<Revocation>()
        rows.each("SELECT device_id, fingerprint, created_at_millis, signature FROM device_revocations ORDER BY device_id, fingerprint") {
            found += Revocation(blob(0), blob(1), getLong(2), blob(3))
        }
        return found
    }

    /** @return how many revocations were new. */
    fun insert(news: Statements): Int {
        for (statement in news.certificates) {
            rows.db.insertWithOnConflict("device_certificates", null, ContentValues().apply {
                put("device_id", statement.device.deviceId.toByteArray())
                put("fingerprint", statement.key.toByteArray())
                put("signing_key", statement.device.signingPublicKey.toByteArray())
                put("static_key", statement.device.staticPublicKey.toByteArray())
                put("created_at_millis", statement.createdAtMillis)
                put("signature", statement.signature.toByteArray())
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        return news.revocations.count(::insertRevocation)
    }

    /** @return false if there was already one of that device and key: the first stays. */
    fun insertRevocation(statement: Revocation): Boolean = rows.db.insertWithOnConflict("device_revocations", null, ContentValues().apply {
        put("device_id", statement.device.toByteArray())
        put("fingerprint", statement.key.toByteArray())
        put("created_at_millis", statement.createdAtMillis)
        put("signature", statement.signature.toByteArray())
    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
}
