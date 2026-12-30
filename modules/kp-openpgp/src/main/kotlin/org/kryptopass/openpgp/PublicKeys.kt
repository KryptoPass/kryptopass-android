package org.kryptopass.openpgp

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.runSanitized

/**
 * The key of another person.
 * @param verified whoever has the phone compared the fingerprint with its owner. Nothing else makes it true.
 */
class PublicKey internal constructor(val fingerprint: String, val certificate: ByteArray, val verified: Boolean) {
    override fun toString() = "PublicKey(verified=$verified)"
}

/**
 * The public keys of other people, a file for each one, apart from the private ones, which are only in kp-keystore. There
 * is one in the whole process. It can be called from any thread, and throws [OpenPgpException] or [IOException].
 */
class PublicKeys(context: Context) {
    private val directory = File(context.noBackupFilesDir, "public-keys")
    private val format = KeyFormat()
    private val turn = Mutex()
    private var kept: LinkedHashMap<String, PublicKey>? = null

    private val mutableAll = MutableStateFlow(emptyList<PublicKey>())
    /** Empty until [load]. */
    val all: StateFlow<List<PublicKey>> = mutableAll.asStateFlow()

    suspend fun load() { turn { kept() } }

    /**
     * Keeps one certificate. Of one that was already here it keeps what both say: an old copy does not undo a
     * revocation, nor whether it was verified, which is about the fingerprint.
     */
    suspend fun add(encoded: ByteArray): PublicKey = turn {
        val new = format.parsePublicCertificate(encoded)
        val fingerprint = format.validateSupportedCertificate(new).fingerprint.fingerprint.uppercase()
        val old = kept()[fingerprint]
        // One that could not be read: it is kept aside, not written over.
        if (old == null) file(fingerprint).run { if (exists() && !renameTo(File(directory, "$fingerprint.damaged"))) throw IOException("not_set_aside") }
        val merged = if (old == null) new else runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
            format.api.mergeCertificate(format.parsePublicCertificate(old.certificate), new)
        }
        put(PublicKey(fingerprint, merged.encoded, old?.verified == true))
    }

    /** The person compared the fingerprint with its owner. */
    suspend fun verify(fingerprint: String) {
        turn { put(PublicKey(fingerprint, (kept()[fingerprint] ?: throw IOException("not_kept")).certificate, true)) }
    }

    suspend fun delete(fingerprint: String) {
        turn {
            if (kept()[fingerprint] == null) return@turn
            file(fingerprint).run { AtomicFile(this).delete(); if (exists()) throw IOException("not_deleted") }
            kept().remove(fingerprint)
            tell()
        }
    }

    private fun put(key: PublicKey): PublicKey {
        kept()
        val content = FORMAT + (if (key.verified) 1 else 0).toByte() + key.certificate
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("directory")
        val file = AtomicFile(file(key.fingerprint))
        val stream = file.startWrite()
        try { stream.write(content); file.finishWrite(stream) } catch (failure: IOException) { file.failWrite(stream); throw failure }
        // AtomicFile only logs a failed rename.
        if (!file.readFully().contentEquals(content)) throw IOException("not_written")
        kept()[key.fingerprint] = key
        tell()
        return key
    }

    private fun kept(): LinkedHashMap<String, PublicKey> = kept ?: run {
        val files = directory.listFiles() ?: if (directory.exists()) throw IOException("directory_unreadable") else emptyArray()
        val read = LinkedHashMap<String, PublicKey>()
        files.filter { FINGERPRINT.matches(it.name) }.sortedBy { it.name }.forEach { file ->
            // One that cannot be read does not take the others with it. It is left where it is.
            try { read[file.name] = read(file) } catch (failure: Exception) { Log.e(TAG, "Not read reason=${(failure as? OpenPgpException)?.code ?: failure.javaClass.simpleName}") }
        }
        kept = read
        tell()
        read
    }

    private fun read(file: File): PublicKey {
        if (file.length() > KeyFormat.MAX_KEY_BYTES + FORMAT.size + 1L) throw IOException("size")
        val content = AtomicFile(file).readFully()
        if (content.size <= FORMAT.size + 1 || !content.copyOf(FORMAT.size).contentEquals(FORMAT)) throw IOException("format")
        val certificate = content.copyOfRange(FORMAT.size + 1, content.size)
        val fingerprint = format.validateSupportedCertificate(format.parsePublicCertificate(certificate)).fingerprint.fingerprint.uppercase()
        if (fingerprint != file.name) throw IOException("name")
        return PublicKey(fingerprint, certificate, content[FORMAT.size] == 1.toByte())
    }

    private fun file(fingerprint: String): File {
        if (!FINGERPRINT.matches(fingerprint)) throw IOException("fingerprint")
        return File(directory, fingerprint)
    }

    private fun tell() { mutableAll.value = kept.orEmpty().values.toList() }

    private suspend fun <T> turn(action: () -> T): T = turn.withLock { withContext(NonCancellable + Dispatchers.IO) { action() } }

    private companion object {
        const val TAG = "KryptoPassPublicKeys"
        val FINGERPRINT = Regex("[0-9A-F]{40}")
        val FORMAT = "KryptoPass public key 1\n".toByteArray()
    }
}
