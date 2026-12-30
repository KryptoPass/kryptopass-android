package org.kryptopass.store

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import java.io.ByteArrayOutputStream
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.SYNC_MAX_BATCH_BYTES
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** Queries with bytes over an open database. It takes no turn and opens no transaction: that is of who calls. */
internal class Rows(val db: SQLiteDatabase) {
    inline fun each(sql: String, vararg args: ByteString, block: Cursor.() -> Unit) {
        db.rawQueryWithFactory(bind(*args), sql, null, "").use { cursor ->
            while (cursor.moveToNext()) cursor.block()
        }
    }

    inline fun execute(sql: String, bind: SQLiteStatement.() -> Unit) {
        db.compileStatement(sql).use {
            it.bind()
            it.executeUpdateDelete()
        }
    }

    fun bind(vararg args: ByteString) = SQLiteDatabase.CursorFactory { _, driver, table, query ->
        args.forEachIndexed { index, value -> query.bindBlob(index + 1, value.toByteArray()) }
        SQLiteCursor(driver, table, query)
    }

    /** Bytes too large for one row, in the rows of [table] whose [column] is [owner]. */
    fun readChunks(table: String, column: String, owner: ByteString, size: Long, limit: Int = SYNC_MAX_BATCH_BYTES): ByteArray {
        if (size !in 0..limit.toLong()) throw SyncException(SyncError.INVALID_STORE)
        val out = ByteArrayOutputStream(size.toInt())
        each("SELECT data FROM $table WHERE $column = ? ORDER BY chunk", owner) { out.write(getBlob(0)) }
        if (out.size().toLong() != size) throw SyncException(SyncError.INVALID_STORE)
        return out.toByteArray()
    }

    fun writeChunks(table: String, column: String, owner: ByteString, bytes: ByteArray) {
        for ((chunk, offset) in (bytes.indices step CHUNK_BYTES).withIndex()) {
            db.insertOrThrow(table, null, ContentValues().apply {
                put(column, owner.toByteArray())
                put("chunk", chunk)
                put("data", bytes.copyOfRange(offset, minOf(offset + CHUNK_BYTES, bytes.size)))
            })
        }
    }

    private companion object { const val CHUNK_BYTES = 48 * 1024 }
}

internal fun Cursor.blob(column: Int): ByteString = getBlob(column).toByteString()

internal fun Cursor.optionalBlob(column: Int): ByteString? = if (isNull(column)) null else blob(column)

internal fun recordKind(value: Int) = RecordKind.fromWire(value) ?: throw SyncException(SyncError.INVALID_STORE)
