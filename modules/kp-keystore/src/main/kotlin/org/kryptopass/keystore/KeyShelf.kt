package org.kryptopass.keystore

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/**
 * A key as it is on the disk.
 *
 * @param locked the key in the format of OpenPGP, with a password on every component.
 * @param fingerOnly the keygrips of the components that came without a password: theirs was made up by the app, and
 *   only the finger has it.
 * @param lock changes with the password, and only then: what [FingerLock] keeps is for one of them.
 * @param order the first one is the one that opens the vault.
 */
internal class StoredKey(
    val fingerprint: String, val certificate: ByteArray, val locked: ByteArray,
    val fingerOnly: Set<String>, val lock: UUID, val order: Long,
) {
    override fun toString() = "StoredKey(<redacted>)"
}

/** The keys are there and cannot be read. Nothing replaces them: only the person can decide to start again. */
class DamagedKeysException(cause: Throwable?) : Exception("keys_damaged", cause)

/** The private keys on the disk, a file for each one: what happens to one does not touch the others. */
internal class KeyShelf(private val context: Context) {
    private fun file(fingerprint: String): PrivateFile {
        check(FINGERPRINT.matches(fingerprint)) { "fingerprint" }
        return PrivateFile(context, FILES + fingerprint)
    }

    fun read(): List<StoredKey> = try {
        PrivateFile.names(context, FILES).map { name ->
            val key = decode(checkNotNull(PrivateFile(context, name).read()) { "missing" })
            check(name == FILES + key.fingerprint) { "name" }
            key
        }.sortedBy { it.order }
    } catch (failure: Exception) { throw DamagedKeysException(failure) }

    fun write(key: StoredKey) = file(key.fingerprint).write(encode(key))
    fun delete(fingerprint: String) = file(fingerprint).delete()

    private fun encode(key: StoredKey): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.write(FORMAT)
            out.writeUTF(key.fingerprint)
            out.writeLong(key.order)
            out.writeLong(key.lock.mostSignificantBits); out.writeLong(key.lock.leastSignificantBits)
            out.writeInt(key.fingerOnly.size); key.fingerOnly.forEach(out::writeUTF)
            out.writeInt(key.certificate.size); out.write(key.certificate)
            out.writeInt(key.locked.size); out.write(key.locked)
        }
    }.toByteArray()

    private fun decode(content: ByteArray): StoredKey = DataInputStream(ByteArrayInputStream(content)).use { input ->
        fun block(size: Int): ByteArray { check(size in 1..input.available()) { "block_size" }; return ByteArray(size).also(input::readFully) }
        check(block(FORMAT.size).contentEquals(FORMAT)) { "format" }
        val fingerprint = input.readUTF()
        val order = input.readLong()
        val lock = UUID(input.readLong(), input.readLong())
        val fingerOnly = input.readInt().let { count -> check(count in 0..MAX_PARTS) { "parts" }; List(count) { input.readUTF() }.toSet() }
        val key = StoredKey(fingerprint, block(input.readInt()), block(input.readInt()), fingerOnly, lock, order)
        check(input.available() == 0) { "length" }
        key
    }

    private companion object {
        const val FILES = "key-"
        const val MAX_PARTS = 64
        val FINGERPRINT = Regex("[0-9A-F]{40}")
        val FORMAT = "KryptoPass key 1\n".toByteArray()
    }
}
