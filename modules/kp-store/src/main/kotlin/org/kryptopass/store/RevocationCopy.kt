package org.kryptopass.store

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.datastore.core.CorruptionException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sealedfile.FileFormat
import org.kryptopass.sealedfile.NewerFormatException
import org.kryptopass.sealedfile.discardCopy
import org.kryptopass.sealedfile.seal
import org.kryptopass.sealedfile.setAside
import org.kryptopass.sealedfile.unseal
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.SYNC_MAX_KEY_SIGNATURE_BYTES
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** What outlives a vault: whom it took its permission back. The vault is the owner; this is its copy. It blocks, and calls nobody. */
internal interface RevocationCopy {
    /**
     * Adds those that are missing. When it returns they are on the disk.
     *
     * @param vault all that the vault has, with the new ones, and never only the new ones: a damaged copy is made again from it.
     * @throws SyncException [SyncError.STORAGE] if they are not on the disk.
     */
    fun keep(vault: List<Revocation>)

    /** Changes nothing. @throws SyncException [SyncError.STORAGE] if it cannot be known. */
    fun look(): Copied
}

internal sealed interface Copied {
    data class Whole(val revocations: List<Revocation>) : Copied
    data object Absent : Copied
    data object Damaged : Copied
}

/** In one sealed file. Not encrypted: there is nothing secret, and the vault keeps the same in clear. */
internal class FileRevocationCopy(private val file: File) : RevocationCopy {
    /** Never taken before the one of the vault. */
    private val lock = Any()

    override fun keep(vault: List<Revocation>): Unit = synchronized(lock) {
        val now = read()
        val have = (now as? Copied.Whole)?.revocations.orEmpty()
        // One for each device and key, the first that came, as in the vault.
        val all = (have + vault).distinctBy { it.device to it.key }
        if (now is Copied.Whole && all.size == have.size) return
        var aside: File? = null
        try {
            // A copy: the file is never missing, not even for a moment.
            if (now == Copied.Damaged) aside = setAside(file)
            write(all)
        } catch (failure: Exception) {
            aside?.let { discardCopy(it, file) }
            Log.w(TAG, "Revocations not kept count=${all.size} reason=${failure.javaClass.simpleName}")
            throw SyncException(SyncError.STORAGE)
        }
        Log.i(TAG, "Revocations kept count=${all.size}")
    }

    override fun look(): Copied = synchronized(lock) { read() }

    private fun read(): Copied = try {
        if (!VaultFolder.isOnDisk(file)) Copied.Absent else Copied.Whole(FORMAT.unseal(file.readBytes()))
    } catch (_: CorruptionException) {
        Copied.Damaged
    } catch (failure: NewerFormatException) {
        throw unknown(failure)
    } catch (failure: IOException) {
        throw unknown(failure)
    } catch (failure: ErrnoException) {
        throw unknown(failure)
    }

    private fun unknown(failure: Exception): SyncException {
        Log.w(TAG, "Revocations not read reason=${failure.javaClass.simpleName}")
        return SyncException(SyncError.STORAGE)
    }

    /** Whole beside it and renamed over, so that there is the earlier one or the new one. */
    private fun write(all: List<Revocation>) {
        val bytes = FORMAT.seal(all)
        val new = File(file.path + ".new")
        new.delete()
        VaultFolder.makePrivateFile(new)
        FileOutputStream(new).use {
            it.write(bytes)
            it.fd.sync()
        }
        Os.rename(new.path, file.path)
        VaultFolder.syncToDisk(checkNotNull(file.parentFile))
    }

    private companion object {
        const val TAG = "KryptoPassStore"
        const val DEVICE_BYTES = 32
        const val MAX_KEY_BYTES = 64
        val FORMAT = FileFormat(1, ::encode) { _, body -> decode(body) }

        /** A row for each: device, fingerprint and signature, each after its length, and the date. */
        fun encode(all: List<Revocation>): ByteArray {
            val rows = all.map { row ->
                require(
                    row.device.size == DEVICE_BYTES && row.key.size in 1..MAX_KEY_BYTES && row.signature.size in 1..SYNC_MAX_KEY_SIGNATURE_BYTES,
                ) { "revocation_length" }
                val out = ByteBuffer.allocate(3 * Short.SIZE_BYTES + row.device.size + row.key.size + row.signature.size + Long.SIZE_BYTES)
                for (part in listOf(row.device, row.key, row.signature)) out.putShort(part.size.toShort()).put(part.toByteArray())
                out.putLong(row.createdAtMillis).array()
            }
            val whole = ByteBuffer.allocate(rows.sumOf { it.size })
            rows.forEach { whole.put(it) }
            return whole.array()
        }

        /** @throws Exception if the body is not one: a length that does not fit, or bytes left over. */
        fun decode(body: ByteArray): List<Revocation> {
            val input = ByteBuffer.wrap(body)
            fun part(): ByteString = ByteArray(input.short.toInt() and 0xffff).also { input.get(it) }.toByteString()
            val all = ArrayList<Revocation>()
            while (input.hasRemaining()) {
                val device = part()
                val key = part()
                val signature = part()
                require(key.size in 1..MAX_KEY_BYTES && signature.size in 1..SYNC_MAX_KEY_SIGNATURE_BYTES) { "revocation_length" }
                all += Revocation(device, key, input.long, signature)
            }
            return all
        }
    }
}
