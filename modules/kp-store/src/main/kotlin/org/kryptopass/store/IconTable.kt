package org.kryptopass.store

import android.content.ContentValues
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.freshId

/** An OpenPGP message with icons for [key], as it is kept. @param id at random. */
class KeptIcons(val id: ByteString, val key: ByteString, val message: ByteString) {
    override fun toString() = "KeptIcons(<redacted>)"
}

/** For each key, the messages with the icons that it may see. When to write and what they hold is for the core to say. */
internal class IconTable(private val rows: Rows) {
    fun of(key: ByteString): List<KeptIcons> = found("WHERE fingerprint = ?", key)

    fun all(): List<KeptIcons> = found("")

    private fun found(which: String, vararg args: ByteString): List<KeptIcons> {
        val found = ArrayList<KeptIcons>()
        rows.each("SELECT id, fingerprint, size FROM icons $which", *args) {
            found += KeptIcons(blob(0), blob(1), rows.readChunks("icon_chunks", "id", blob(0), getLong(2), MAX_BYTES).toByteString())
        }
        return found
    }

    /** @return the id of the new one. */
    fun add(key: ByteString, message: ByteString): ByteString {
        val id = freshId()
        rows.db.insertOrThrow("icons", null, ContentValues().apply {
            put("id", id.toByteArray())
            put("fingerprint", key.toByteArray())
            put("size", message.size)
        })
        rows.writeChunks("icon_chunks", "id", id, message.toByteArray())
        return id
    }

    fun remove(key: ByteString, ids: List<ByteString>) = ids.forEach { id ->
        rows.execute("DELETE FROM icons WHERE id = ? AND fingerprint = ?") {
            bindBlob(1, id.toByteArray())
            bindBlob(2, key.toByteArray())
        }
    }

    private companion object {
        /** What the OpenPGP of this phone writes at most. */
        const val MAX_BYTES = 129 * 1024 * 1024
    }
}
