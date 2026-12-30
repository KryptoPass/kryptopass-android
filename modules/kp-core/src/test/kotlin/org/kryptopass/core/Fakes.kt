package org.kryptopass.core

import okio.ByteString
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.MemorySyncStore
import org.kryptopass.sync.Statements
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash

/** Marks plaintext with its recipients, so readable and unreadable behave as with OpenPGP. */
internal class FakeCipher(private val held: Set<String>, private val certificates: Set<String> = held) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, recipients: List<String>): ByteArray {
        if (!certificates.containsAll(recipients)) throw VaultException(VaultException.Code.MISSING_CERTIFICATE)
        return (recipients.joinToString(",") + "|").toByteArray() + plaintext.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray? {
        val split = ciphertext.indexOf('|'.code.toByte())
        val recipients = String(ciphertext, 0, split).split(',')
        if (recipients.none { it in held }) return null
        return ciphertext.copyOfRange(split + 1, ciphertext.size).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }
}

internal class MemoryVaultStore : MemorySyncStore(), VaultStore {
    override fun appendLocal(version: Version, blobs: List<ByteString>, expectedHeads: List<ByteString>) {
        if (heads(version.recordId) != expectedHeads.sortedWith(UNSIGNED_BYTES)) {
            throw VaultException(VaultException.Code.STALE)
        }
        blobs.forEach { this.blobs[blobHash(it)] = it }
        versions[version.versionId] = version
    }

    override fun removeLocal(deletion: Deletion, expectedHeads: List<ByteString>) {
        if (heads(deletion.recordId) != expectedHeads.sortedWith(UNSIGNED_BYTES)) {
            throw VaultException(VaultException.Code.STALE)
        }
        purge(deletion.recordId)
        deletions[deletion.recordId] = deletion
        collect()
    }

    override fun heads(record: ByteString): List<ByteString> = headsOf(record)

    val kept = ArrayList<Recoverable>()

    override fun setAsideFrom(peer: ByteString): Int = 0

    override fun recoverable(): List<Recoverable> = kept.toList()

    override fun forgetRecoverable(version: ByteString) {
        kept.removeAll { it.version.versionId == version }
    }

    override fun join(versions: List<Version>, blobs: Map<ByteString, ByteString>, statements: Statements) {
        versions.forEach { version ->
            check(version.parents.all { this.versions[it.versionId]?.hash() == it.objectHash })
            version.blobs().forEach { this.blobs[it] = blobs.getValue(it) }
            this.versions[version.versionId] = version
        }
        addStatements(statements)
    }

    fun lose(blob: ByteString) { blobs.remove(blob) }

    fun allVersions(): List<Version> = versions.values.toList()
}
