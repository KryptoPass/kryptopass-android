package org.kryptopass.android.vault.storage

import android.content.Context
import androidx.biometric.BiometricPrompt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kryptopass.android.security.AeadKeyProvider
import org.kryptopass.android.security.AndroidKeystoreAeadKeyProvider
import org.kryptopass.android.security.PreparedAead
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import java.security.MessageDigest
import javax.crypto.Cipher

/** Where one identity set lives: its file, Keystore alias and authenticated-data domain. */
enum class OpenPgpKeyStoreProfile(
    internal val directoryName: String,
    internal val keyProfileId: ProfileId,
    internal val aadDomain: String,
) {
    NORMAL(
        "kryptopass-openpgp-keyring-v1",
        requireProfileId("openpgp-keyring-v1"),
        "org.kryptopass.android.openpgp-keyring.v1\u0000",
    ),
    SYNTHETIC_DEBUG(
        "kryptopass-openpgp-synthetic-debug-keyring-v1",
        requireProfileId("openpgp-synthetic-debug-keyring-v1"),
        "org.kryptopass.android.openpgp-synthetic-debug-keyring.v1\u0000",
    ),
}

private fun requireProfileId(value: String): ProfileId = when (val parsed = ProfileId.parse(value)) {
    is SecurityResult.Success -> parsed.value
    is SecurityResult.Failure -> error("Invalid built-in OpenPGP profile identifier")
}

/** Public OpenPGP identity metadata. The secret key is never exposed by this type. */
class StoredOpenPgpIdentity(
    publicCertificate: ByteArray,
    val fingerprint: String,
) {
    private val certificateBytes = publicCertificate.copyOf()

    /** Returns a defensive copy of the public certificate bytes. */
    val publicCertificate: ByteArray
        get() = certificateBytes.copyOf()

    override fun toString(): String =
        "StoredOpenPgpIdentity(fingerprint=<redacted>, publicCertificate=<redacted>)"
}

/** An authenticated write of identity storage, finalized only by its exact biometric cipher. */
interface PendingKeyRingWrite : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject

    fun finish(authenticatedCipher: Cipher): SecurityResult<Unit>
}

/** One passphrase-protected secret-key block read from storage. The caller must [wipe] it. */
class ProtectedKeyBlock(val fingerprint: String, val bytes: ByteArray) {
    var remembered: RememberedPassphrase? = null
    internal var revision: ByteArray? = null
    fun wipe() { bytes.fill(0); remembered?.wipe(); revision?.fill(0) }

    override fun toString(): String = "ProtectedKeyBlock(<redacted>)"
}

/** Wipes every block in this list. */
fun List<ProtectedKeyBlock>.wipeAll() = forEach { it.wipe() }

/** Result of [OpenPgpKeyRing.addIdentity]; nothing in it carries key material. */
sealed interface AddIdentityOutcome {
    object Added : AddIdentityOutcome

    /** The user dismissed the biometric prompt; nothing was written. */
    object Cancelled : AddIdentityOutcome

    /** The key is already held or the limit is reached; nothing was written. */
    data class Refused(val reason: AddIdentityRefusal) : AddIdentityOutcome

    data class Failed(val code: SecurityError) : AddIdentityOutcome
}

enum class AddIdentityRefusal(val message: String) {
    DUPLICATE("Este teléfono ya tiene esa clave."),
    LIMIT("Límite de claves alcanzado."),
}

/** One biometric unlock of the stored secret-key blocks; [finish] returns them in stored order. */
class PendingOpenPgpKeysRead internal constructor(
    private val prepared: PreparedAead,
    private val ciphertext: ByteArray,
    private val fingerprints: List<String>,
    private val revision: ByteArray,
) : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject
        get() = prepared.cryptoObject

    private var finished = false

    /** The returned blocks are caller-owned; wipe them after use. */
    @Synchronized
    fun finish(authenticatedCipher: Cipher): SecurityResult<List<ProtectedKeyBlock>> {
        if (finished) return failure(SecurityError.INVALID_OPERATION)
        finished = true
        val plaintext = try {
            when (val result = prepared.finish(authenticatedCipher, ciphertext)) {
                is SecurityResult.Failure -> return result
                is SecurityResult.Success -> result.value
            }
        } catch (_: Exception) {
            return failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            ciphertext.fill(0)
            cleanupRing { prepared.close() }
        }
        return try {
            OpenPgpKeyRing.splitPayload(plaintext, fingerprints)?.let { blocks ->
                blocks.forEach { it.revision = revision.copyOf() }
                SecurityResult.Success(blocks)
            }
                ?: failure(SecurityError.CORRUPT_RECORD)
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    override fun close() {
        if (finished) return
        finished = true
        ciphertext.fill(0)
        cleanupRing { prepared.close() }
    }

    override fun toString(): String = "PendingOpenPgpKeysRead(<redacted>)"
}

/**
 * Ordered set of up to [MAX_IDENTITIES] private OpenPGP identities, unique by fingerprint. The
 * first is the phone's primary identity.
 *
 * One sealed record holds every identity under its own Keystore alias, from the first one on, so a
 * single biometric operation opens all blocks. The record is replaced atomically: a crash at any
 * point leaves the previous set or the new one. An alias without a record is accepted only as the
 * trace of an interrupted first write or removal (see [KeyRingFile.markUnsealedAlias]); otherwise
 * the storage is refused and nothing replaces it.
 * Calls are synchronous unless marked `suspend` and should run off the main thread.
 */
class OpenPgpKeyRing internal constructor(
    private val file: KeyRingFile,
    private val keyProvider: AeadKeyProvider,
    private val profile: OpenPgpKeyStoreProfile,
) {
    constructor(
        context: Context,
        keyProvider: AeadKeyProvider = AndroidKeystoreAeadKeyProvider(),
        profile: OpenPgpKeyStoreProfile = OpenPgpKeyStoreProfile.NORMAL,
    ) : this(AndroidAtomicKeyRingFile(context, profile.directoryName), keyProvider, profile)

    /** Public metadata of every held identity in stored order; empty when none. */
    fun readIdentities(): SecurityResult<List<StoredOpenPgpIdentity>> {
        finishInterrupted()
        // Read before the record: a first write that completes meanwhile is not a mismatch.
        val unsealedExpected = file.unsealedAliasMarked()
        val ring = when (val read = readRing()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        return try {
            val exists = when (val alias = keyProvider.containsKey(profile.keyProfileId)) {
                is SecurityResult.Failure -> return alias
                is SecurityResult.Success -> alias.value
            }
            when {
                ring != null && exists ->
                    SecurityResult.Success(ring.entries.map { StoredOpenPgpIdentity(it.certificate, it.fingerprint) })
                ring == null && (!exists || unsealedExpected || file.unsealedAliasMarked()) -> SecurityResult.Success(emptyList())
                else -> failure(SecurityError.PROFILE_MISMATCH)
            }
        } catch (_: Exception) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } finally {
            ring?.clear()
        }
    }

    /**
     * Settles what a crash during a first write or a removal left behind. Does nothing while such a
     * step is in progress, since it holds the reservation.
     */
    private fun finishInterrupted() {
        if (!file.unsealedAliasMarked()) return
        val reservation = (file.reserve() as? SecurityResult.Success)?.value ?: return
        try {
            val stored = (file.read() as? SecurityResult.Success ?: return).value
            if (stored != null) {
                stored.fill(0)
                file.clearUnsealedAliasMark()
            } else if (keyProvider.deleteKey(profile.keyProfileId) is SecurityResult.Success) {
                file.clearUnsealedAliasMark()
            }
        } catch (_: Exception) {
            // The mark stays, and the next read tries again.
        } finally {
            cleanupRing { reservation.close() }
        }
    }

    /** Prepares one biometric operation that opens every held identity's protected block. */
    fun prepareUnlockAll(): SecurityResult<PendingOpenPgpKeysRead> {
        val revision = when (val read = storageRevision()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        val ring = when (val read = readRing()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (ring == null) return failure(SecurityError.NOT_FOUND)
        try {
            when (val alias = keyProvider.containsKey(profile.keyProfileId)) {
                is SecurityResult.Failure -> return alias
                is SecurityResult.Success -> if (!alias.value) return failure(SecurityError.PROFILE_MISMATCH)
            }
            val aad = ringAad(ring.header)
            val iv = ring.iv.copyOf()
            val initialized = try {
                keyProvider.prepareDecrypt(profile.keyProfileId, iv, aad)
            } finally {
                aad.fill(0)
                iv.fill(0)
            }
            val operation = when (initialized) {
                is SecurityResult.Failure -> return initialized
                is SecurityResult.Success -> initialized.value
            }
            val preparedIv = operation.iv
            val sameIv = preparedIv.contentEquals(ring.iv)
            preparedIv.fill(0)
            if (!sameIv) {
                cleanupRing { operation.close() }
                return failure(SecurityError.CRYPTO_FAILURE)
            }
            return SecurityResult.Success(
                PendingOpenPgpKeysRead(operation, ring.ciphertext.copyOf(), ring.entries.map { it.fingerprint }, revision),
            )
        } catch (_: Exception) {
            return failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            ring.clear()
        }
    }

    /**
     * Adds [fingerprint] as a new identity, after the caller validated the key and certificate with
     * the OpenPGP engine. Never replaces or modifies a held identity. With an existing identity
     * this takes two biometric operations: one to read the current blocks, one to seal the new set.
     * [beforeCommit] runs right before the final write, for callers that track "may have persisted".
     */
    suspend fun addIdentity(
        protectedKey: ByteArray,
        publicCertificate: ByteArray,
        fingerprint: String,
        authenticate: suspend (BiometricPrompt.CryptoObject) -> Cipher?,
        beforeCommit: () -> Unit = {},
    ): AddIdentityOutcome {
        val canonical = canonical(fingerprint) ?: return AddIdentityOutcome.Failed(SecurityError.PROFILE_MISMATCH)
        val held = when (val read = withContext(Dispatchers.IO) { readIdentities() }) {
            is SecurityResult.Failure -> return AddIdentityOutcome.Failed(read.code)
            is SecurityResult.Success -> read.value
        }
        if (held.any { it.fingerprint == canonical }) return AddIdentityOutcome.Refused(AddIdentityRefusal.DUPLICATE)
        if (held.size >= MAX_IDENTITIES) return AddIdentityOutcome.Refused(AddIdentityRefusal.LIMIT)
        var existing: List<ProtectedKeyBlock> = emptyList()
        var pending: PendingKeyRingWrite? = null
        try {
            if (held.isEmpty()) {
                val first = RingInput(canonical, publicCertificate.copyOf(), protectedKey.copyOf())
                pending = when (val prepared = withContext(Dispatchers.IO) { prepareRingWrite(listOf(first), expected = null) }) {
                    is SecurityResult.Failure -> return AddIdentityOutcome.Failed(prepared.code)
                    is SecurityResult.Success -> prepared.value
                }
            } else {
                val read = when (val prepared = withContext(Dispatchers.IO) { prepareUnlockAll() }) {
                    is SecurityResult.Failure -> return AddIdentityOutcome.Failed(prepared.code)
                    is SecurityResult.Success -> prepared.value
                }
                try {
                    val cipher = authenticate(read.cryptoObject) ?: return AddIdentityOutcome.Cancelled
                    existing = when (val blocks = withContext(Dispatchers.IO) { read.finish(cipher) }) {
                        is SecurityResult.Failure -> return AddIdentityOutcome.Failed(blocks.code)
                        is SecurityResult.Success -> blocks.value
                    }
                } finally {
                    read.close()
                }
                val entries = held.map { identity ->
                    val block = existing.firstOrNull { it.fingerprint == identity.fingerprint }
                        ?: return AddIdentityOutcome.Failed(SecurityError.PROFILE_MISMATCH)
                    RingInput(identity.fingerprint, identity.publicCertificate, block.bytes.copyOf(), block.remembered?.copyOwned())
                } + RingInput(canonical, publicCertificate.copyOf(), protectedKey.copyOf())
                val revision = existing.firstOrNull()?.revision
                    ?: return AddIdentityOutcome.Failed(SecurityError.INVALID_OPERATION)
                pending = when (val prepared = withContext(Dispatchers.IO) { prepareRingWrite(entries, revision) }) {
                    is SecurityResult.Failure -> return AddIdentityOutcome.Failed(prepared.code)
                    is SecurityResult.Success -> prepared.value
                }
            }
            val cipher = authenticate(checkNotNull(pending).cryptoObject) ?: return AddIdentityOutcome.Cancelled
            beforeCommit()
            return when (val result = withContext(Dispatchers.IO) { checkNotNull(pending).finish(cipher) }) {
                is SecurityResult.Failure -> AddIdentityOutcome.Failed(result.code)
                is SecurityResult.Success -> AddIdentityOutcome.Added
            }
        } finally {
            existing.wipeAll()
            pending?.close()
        }
    }

    /** Whether [fingerprint] is held, for callers that must learn whether a write may have landed. */
    fun holds(fingerprint: String): SecurityResult<Boolean> = when (val all = readIdentities()) {
        is SecurityResult.Failure -> all
        is SecurityResult.Success -> SecurityResult.Success(all.value.any { it.fingerprint == fingerprint })
    }

    /**
     * Prepares replacing one held identity by a newer version of itself (an edited key). [blocks]
     * are all current blocks as returned by [PendingOpenPgpKeysRead.finish]. Never adds or removes
     * an identity. Finalized by the biometric cipher of this operation.
     */
    fun prepareReplace(
        blocks: List<ProtectedKeyBlock>,
        fingerprint: String,
        protectedKey: ByteArray,
        publicCertificate: ByteArray,
    ): SecurityResult<PendingKeyRingWrite> {
        val canonical = canonical(fingerprint) ?: return failure(SecurityError.PROFILE_MISMATCH)
        val ring = when (val read = readRing()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (ring == null) return failure(SecurityError.NOT_FOUND)
        try {
            if (ring.entries.none { it.fingerprint == canonical }) return failure(SecurityError.PROFILE_MISMATCH)
            val entries = ring.entries.map { meta ->
                if (meta.fingerprint == canonical) {
                    RingInput(canonical, publicCertificate.copyOf(), protectedKey.copyOf())
                } else {
                    val block = blocks.firstOrNull { it.fingerprint == meta.fingerprint }
                        ?: return failure(SecurityError.PROFILE_MISMATCH)
                    RingInput(meta.fingerprint, meta.certificate.copyOf(), block.bytes.copyOf(), block.remembered?.copyOwned())
                }
            }
            val revision = blocks.firstOrNull()?.revision ?: run {
                entries.forEach { it.wipe() }
                return failure(SecurityError.INVALID_OPERATION)
            }
            return prepareRingWrite(entries, revision)
        } finally {
            ring.clear()
        }
    }

    /**
     * Replaces only the remembered credentials named in [credentials] (null forgets one); all
     * private blocks and the other credentials stay intact.
     */
    fun prepareRemembered(
        blocks: List<ProtectedKeyBlock>,
        credentials: Map<String, RememberedPassphrase?>,
    ): SecurityResult<PendingKeyRingWrite> {
        val identities = when (val read = readIdentities()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (credentials.isEmpty() || credentials.keys.any { wanted -> identities.none { it.fingerprint == wanted } } ||
            blocks.size != identities.size ||
            identities.any { identity -> blocks.none { it.fingerprint == identity.fingerprint } }
        ) return failure(SecurityError.PROFILE_MISMATCH)
        val expected = blocks.firstOrNull()?.revision ?: return failure(SecurityError.INVALID_OPERATION)
        val entries = identities.map { identity ->
            val block = blocks.first { it.fingerprint == identity.fingerprint }
            RingInput(identity.fingerprint, identity.publicCertificate, block.bytes.copyOf(),
                (if (identity.fingerprint in credentials) credentials[identity.fingerprint] else block.remembered)?.copyOwned())
        }
        return prepareRingWrite(entries, expected)
    }

    private fun storageRevision(): SecurityResult<ByteArray> {
        val ring = when (val read = file.read()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        val bytes = ring ?: ByteArray(0)
        return try { SecurityResult.Success(MessageDigest.getInstance("SHA-256").digest(bytes)) }
        finally { bytes.fill(0) }
    }

    /** Rejects stale writes after another approval, key edit or removal during a biometric prompt. */
    private inner class GuardedWrite(private val expected: ByteArray, private val inner: PendingKeyRingWrite) : PendingKeyRingWrite {
        override val cryptoObject get() = inner.cryptoObject
        override fun finish(authenticatedCipher: Cipher): SecurityResult<Unit> = synchronized(WRITE_LOCK) {
            val actual = when (val revision = storageRevision()) {
                is SecurityResult.Failure -> { inner.close(); return@synchronized revision }
                is SecurityResult.Success -> revision.value
            }
            val matches = actual.contentEquals(expected)
            actual.fill(0)
            if (!matches) { inner.close(); return@synchronized failure(SecurityError.INVALID_OPERATION) }
            inner.finish(authenticatedCipher)
        }
        override fun close() = inner.close()
    }

    /**
     * Prepares the ring without [fingerprint]; at least one other identity must remain (use
     * [removeAll] for the last one). [blocks] are all current blocks. Order of the rest is
     * preserved, so the next identity becomes primary when the first is removed.
     */
    fun prepareRemove(blocks: List<ProtectedKeyBlock>, fingerprint: String): SecurityResult<PendingKeyRingWrite> {
        val ring = when (val read = readRing()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        } ?: return failure(SecurityError.INVALID_OPERATION)
        try {
            if (ring.entries.none { it.fingerprint == fingerprint } || ring.entries.size < 2) {
                return failure(SecurityError.INVALID_OPERATION)
            }
            val entries = ring.entries.filter { it.fingerprint != fingerprint }.map { meta ->
                val block = blocks.firstOrNull { it.fingerprint == meta.fingerprint }
                    ?: return failure(SecurityError.PROFILE_MISMATCH)
                RingInput(meta.fingerprint, meta.certificate.copyOf(), block.bytes.copyOf(), block.remembered?.copyOwned())
            }
            val revision = blocks.firstOrNull()?.revision ?: run {
                entries.forEach { it.wipe() }
                return failure(SecurityError.INVALID_OPERATION)
            }
            return prepareRingWrite(entries, revision)
        } finally {
            ring.clear()
        }
    }

    /**
     * Removes every identity (the last one being removed): the record first, then its alias. A
     * crash in between leaves a marked alias that the next read deletes. Refused while a first
     * write is in progress. Needs no further biometric operation.
     */
    fun removeAll(): SecurityResult<Unit> = synchronized(WRITE_LOCK) {
        val reservation = when (val reserved = file.reserve()) {
            is SecurityResult.Failure -> return@synchronized reserved
            is SecurityResult.Success -> reserved.value
        }
        try {
            when (val marked = file.markUnsealedAlias()) {
                is SecurityResult.Failure -> return@synchronized marked
                is SecurityResult.Success -> Unit
            }
            when (val deleted = file.delete()) {
                is SecurityResult.Failure -> return@synchronized deleted
                is SecurityResult.Success -> Unit
            }
            when (val deleted = keyProvider.deleteKey(profile.keyProfileId)) {
                is SecurityResult.Failure -> return@synchronized deleted
                is SecurityResult.Success -> Unit
            }
            file.clearUnsealedAliasMark()
            SecurityResult.Success(Unit)
        } finally {
            cleanupRing { reservation.close() }
        }
    }

    /**
     * Seals [entries] as the whole ring; takes ownership of the byte arrays in [entries]. With no
     * [expected] revision this is the first write: it creates the alias and refuses to overwrite a
     * record. Otherwise it replaces the record of that revision with the same alias.
     */
    private fun prepareRingWrite(entries: List<RingInput>, expected: ByteArray?): SecurityResult<PendingKeyRingWrite> {
        fun wipe() = entries.forEach { it.wipe() }
        if (entries.isEmpty() || entries.size > MAX_IDENTITIES ||
            entries.map { it.fingerprint }.toSet().size != entries.size
        ) {
            wipe()
            return failure(SecurityError.INVALID_OPERATION)
        }
        val header = buildHeader(entries.map { RingMeta(it.fingerprint, it.certificate) })
        val keyPayload = joinPayload(entries.map { it.key })
        val credentials = RememberedPassphraseCodec.encode(entries.map { it.remembered })
        val payload = try { keyPayload + credentials } finally { keyPayload.fill(0); credentials.fill(0) }
        val total = HEADER_FIXED_BYTES.toLong() + header.size + payload.size + GCM_TAG_BYTES
        if (entries.any { it.key.isEmpty() || it.key.size > MAX_KEY_BYTES || it.certificate.isEmpty() ||
                it.certificate.size > MAX_CERTIFICATE_BYTES } || total > MAX_RING_BYTES
        ) {
            wipe()
            payload.fill(0)
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        var reservation: KeyRingReservation? = null
        var createdAlias = false
        var prepared: PreparedAead? = null
        var transferred = false
        try {
            val replacing = expected != null
            if (!replacing) {
                reservation = when (val reserved = file.reserve()) {
                    is SecurityResult.Failure -> return reserved
                    is SecurityResult.Success -> reserved.value
                }
            }
            val recordExists = when (val read = file.read()) {
                is SecurityResult.Failure -> return read
                is SecurityResult.Success -> read.value.also { it?.fill(0) } != null
            }
            val aliasExists = when (val alias = keyProvider.containsKey(profile.keyProfileId)) {
                is SecurityResult.Failure -> return alias
                is SecurityResult.Success -> alias.value
            }
            if (replacing) {
                if (!recordExists) return failure(SecurityError.NOT_FOUND)
                if (!aliasExists) return failure(SecurityError.PROFILE_MISMATCH)
            } else {
                if (recordExists) return failure(SecurityError.ALREADY_EXISTS)
                if (aliasExists) {
                    if (!file.unsealedAliasMarked()) return failure(SecurityError.PROFILE_MISMATCH)
                    // It seals nothing: a fresh key replaces it.
                    when (val deleted = keyProvider.deleteKey(profile.keyProfileId)) {
                        is SecurityResult.Failure -> return deleted
                        is SecurityResult.Success -> Unit
                    }
                }
                when (val marked = file.markUnsealedAlias()) {
                    is SecurityResult.Failure -> return marked
                    is SecurityResult.Success -> Unit
                }
                when (val created = keyProvider.createKey(profile.keyProfileId)) {
                    is SecurityResult.Failure -> return created
                    is SecurityResult.Success -> createdAlias = true
                }
            }
            val aad = ringAad(header)
            val initialized = try {
                keyProvider.prepareEncrypt(profile.keyProfileId, aad)
            } finally {
                aad.fill(0)
            }
            val operation = when (initialized) {
                is SecurityResult.Failure -> return initialized
                is SecurityResult.Success -> initialized.value
            }
            prepared = operation
            val iv = operation.iv
            val validIv = iv.size == IV_BYTES
            iv.fill(0)
            if (!validIv) return failure(SecurityError.CRYPTO_FAILURE)
            transferred = true
            val write = PendingRingWrite(
                file = file,
                keyProvider = keyProvider,
                keyProfileId = profile.keyProfileId,
                payload = WipedBytes(payload),
                header = header,
                entries = entries,
                prepared = operation,
                reservation = reservation,
                createdAlias = createdAlias,
                replacing = replacing,
            )
            return SecurityResult.Success(if (expected == null) write else GuardedWrite(expected, write))
        } catch (_: Exception) {
            return failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            if (!transferred) {
                cleanupRing { prepared?.close() }
                wipe()
                payload.fill(0)
                if (createdAlias) discardAlias(file, keyProvider, profile.keyProfileId)
                cleanupRing { reservation?.close() }
            }
        }
    }

    private fun readRing(): SecurityResult<ParsedRing?> {
        val stored = when (val read = try {
            file.read()
        } catch (_: Exception) {
            return failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        } ?: return SecurityResult.Success(null)
        return try {
            parseRing(stored)?.let { SecurityResult.Success(it) } ?: failure(SecurityError.CORRUPT_RECORD)
        } finally {
            stored.fill(0)
        }
    }

    private fun ringAad(header: ByteArray): ByteArray {
        val domain = profile.aadDomain.toByteArray(Charsets.US_ASCII)
        val hash = MessageDigest.getInstance("SHA-256").digest(header)
        try {
            return ByteArray(domain.size + 1 + hash.size).also { aad ->
                domain.copyInto(aad, 0)
                aad[domain.size] = RING_VERSION.toByte()
                hash.copyInto(aad, domain.size + 1)
            }
        } finally {
            domain.fill(0)
            hash.fill(0)
        }
    }

    companion object {
        const val MAX_IDENTITIES = 8
        private const val MAX_KEY_BYTES = 1024 * 1024
        private const val MAX_CERTIFICATE_BYTES = 1024 * 1024
        private const val MAX_RING_BYTES = 2L * 1024 * 1024
        private const val IV_BYTES = 12
        private const val GCM_TAG_BYTES = 16
        private const val RING_VERSION = 1
        private val WRITE_LOCK = Any()
        private const val HEADER_FIXED_BYTES = 4 + 1 + 1 + IV_BYTES + 4
        private val RING_MAGIC = byteArrayOf(0x4b, 0x50, 0x52, 0x47) // "KPRG"

        private fun canonical(value: String): String? {
            if (value.length != 40 && value.length != 64) return null
            if (value.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
            return value
        }

        /** Concatenates blocks as `u32 length || bytes`; the caller owns the result. */
        internal fun joinPayload(blocks: List<ByteArray>): ByteArray {
            val out = ByteArray(blocks.sumOf { 4 + it.size })
            var offset = 0
            for (block in blocks) {
                writeU32(out, offset, block.size)
                offset += 4
                block.copyInto(out, offset)
                offset += block.size
            }
            return out
        }

        /** Splits the sealed payload; null unless it yields one block per fingerprint and the credentials. */
        internal fun splitPayload(payload: ByteArray, fingerprints: List<String>): List<ProtectedKeyBlock>? {
            val blocks = ArrayList<ProtectedKeyBlock>(fingerprints.size)
            var offset = 0
            for (fingerprint in fingerprints) {
                if (offset + 4 > payload.size) {
                    blocks.wipeAll()
                    return null
                }
                val length = readU32(payload, offset)
                offset += 4
                if (length !in 1..MAX_KEY_BYTES.toLong() || offset + length > payload.size) {
                    blocks.wipeAll()
                    return null
                }
                blocks += ProtectedKeyBlock(fingerprint, payload.copyOfRange(offset, offset + length.toInt()))
                offset += length.toInt()
            }
            // The remembered-credential section follows the blocks, even when it holds none.
            if (offset == payload.size || !RememberedPassphraseCodec.decode(payload, offset, blocks)) {
                blocks.wipeAll()
                return null
            }
            return blocks
        }

        private fun buildHeader(entries: List<RingMeta>): ByteArray {
            val fingerprints = entries.map { it.fingerprint.toByteArray(Charsets.US_ASCII) }
            val out = ByteArray(1 + entries.indices.sumOf { 2 + 4 + fingerprints[it].size + entries[it].certificate.size })
            var offset = 0
            out[offset++] = entries.size.toByte()
            for (index in entries.indices) {
                val fingerprint = fingerprints[index]
                val certificate = entries[index].certificate
                writeU16(out, offset, fingerprint.size)
                offset += 2
                writeU32(out, offset, certificate.size)
                offset += 4
                fingerprint.copyInto(out, offset)
                offset += fingerprint.size
                certificate.copyInto(out, offset)
                offset += certificate.size
            }
            return out
        }

        internal fun encodeRing(header: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray? {
            if (iv.size != IV_BYTES || ciphertext.size <= GCM_TAG_BYTES) return null
            val total = 4L + 1 + IV_BYTES + 4 + header.size + ciphertext.size
            if (total > MAX_RING_BYTES) return null
            val out = ByteArray(total.toInt())
            var offset = 0
            RING_MAGIC.copyInto(out, offset)
            offset += RING_MAGIC.size
            out[offset++] = RING_VERSION.toByte()
            iv.copyInto(out, offset)
            offset += IV_BYTES
            writeU32(out, offset, ciphertext.size)
            offset += 4
            // header starts with the entry count, followed by each entry's public metadata.
            header.copyInto(out, offset)
            offset += header.size
            ciphertext.copyInto(out, offset)
            return out
        }

        private fun parseRing(envelope: ByteArray): ParsedRing? {
            val fixed = 4 + 1 + IV_BYTES + 4
            if (envelope.size < fixed + 1 + GCM_TAG_BYTES + 1 || envelope.size > MAX_RING_BYTES) return null
            if (!envelope.copyOfRange(0, RING_MAGIC.size).contentEquals(RING_MAGIC) ||
                envelope[4].toInt() != RING_VERSION
            ) {
                return null
            }
            val iv = envelope.copyOfRange(5, 5 + IV_BYTES)
            val ciphertextLength = readU32(envelope, 5 + IV_BYTES)
            if (ciphertextLength !in (GCM_TAG_BYTES + 1).toLong()..(MAX_RING_BYTES)) return null
            val ciphertextStart = envelope.size - ciphertextLength
            if (ciphertextStart < fixed + 1) return null
            var offset = fixed
            val count = envelope[offset++].toInt() and 0xff
            if (count !in 1..MAX_IDENTITIES) return null
            val entries = ArrayList<RingMeta>(count)
            repeat(count) {
                if (offset + 6 > ciphertextStart) return null
                val fingerprintLength = readU16(envelope, offset)
                val certificateLength = readU32(envelope, offset + 2)
                offset += 6
                if ((fingerprintLength != 40 && fingerprintLength != 64) ||
                    certificateLength !in 1..MAX_CERTIFICATE_BYTES.toLong() ||
                    offset + fingerprintLength + certificateLength > ciphertextStart
                ) {
                    return null
                }
                val fingerprint = String(envelope, offset, fingerprintLength, Charsets.US_ASCII)
                offset += fingerprintLength
                if (canonical(fingerprint) == null || entries.any { it.fingerprint == fingerprint }) return null
                entries += RingMeta(fingerprint, envelope.copyOfRange(offset, offset + certificateLength.toInt()))
                offset += certificateLength.toInt()
            }
            if (offset.toLong() != ciphertextStart) return null
            return ParsedRing(
                entries = entries,
                iv = iv,
                ciphertext = envelope.copyOfRange(ciphertextStart.toInt(), envelope.size),
                header = envelope.copyOfRange(fixed, ciphertextStart.toInt()),
            )
        }

        private fun readU16(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        private fun writeU16(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 8).toByte()
            bytes[offset + 1] = value.toByte()
        }

        private fun readU32(bytes: ByteArray, offset: Int): Long =
            ((bytes[offset].toLong() and 0xff) shl 24) or
                ((bytes[offset + 1].toLong() and 0xff) shl 16) or
                ((bytes[offset + 2].toLong() and 0xff) shl 8) or
                (bytes[offset + 3].toLong() and 0xff)

        private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }
    }

    private class RingMeta(val fingerprint: String, val certificate: ByteArray)

    private class RingInput(val fingerprint: String, val certificate: ByteArray, val key: ByteArray, val remembered: RememberedPassphrase? = null) {
        fun wipe() {
            certificate.fill(0)
            key.fill(0)
            remembered?.wipe()
        }
    }

    private class ParsedRing(
        val entries: List<RingMeta>,
        val iv: ByteArray,
        val ciphertext: ByteArray,
        val header: ByteArray,
    ) {
        fun clear() {
            entries.forEach { it.certificate.fill(0) }
            iv.fill(0)
            ciphertext.fill(0)
            header.fill(0)
        }
    }

    /** Owns the secret payload of one ring write until finalization or cancellation. */
    private class PendingRingWrite(
        private val file: KeyRingFile,
        private val keyProvider: AeadKeyProvider,
        private val keyProfileId: ProfileId,
        private val payload: WipedBytes,
        private val header: ByteArray,
        private val entries: List<RingInput>,
        private val prepared: PreparedAead,
        private val reservation: KeyRingReservation?,
        private val createdAlias: Boolean,
        private val replacing: Boolean,
    ) : PendingKeyRingWrite {
        override val cryptoObject: BiometricPrompt.CryptoObject
            get() = prepared.cryptoObject

        private var finished = false

        @Synchronized
        override fun finish(authenticatedCipher: Cipher): SecurityResult<Unit> {
            if (finished) return failure(SecurityError.INVALID_OPERATION)
            finished = true
            var storageAttempted = false
            val result: SecurityResult<Unit> = try {
                when (val encrypted = payload.useBorrowed { bytes -> prepared.finish(authenticatedCipher, bytes) }) {
                    is SecurityResult.Failure -> encrypted
                    is SecurityResult.Success -> {
                        val ciphertext = encrypted.value
                        val iv = try {
                            prepared.iv
                        } catch (_: Exception) {
                            null
                        }
                        try {
                            val envelope = if (iv == null) null else encodeRing(header, iv, ciphertext)
                            if (envelope == null) {
                                failure(SecurityError.CRYPTO_FAILURE)
                            } else {
                                try {
                                    storageAttempted = true
                                    if (replacing) file.replace(envelope) else file.create(envelope)
                                } finally {
                                    envelope.fill(0)
                                }
                            }
                        } finally {
                            iv?.fill(0)
                            ciphertext.fill(0)
                        }
                    }
                }
            } catch (_: Exception) {
                failure(SecurityError.CRYPTO_FAILURE)
            }
            try {
                // Never delete an alias after the file may have landed; only an alias created by an
                // attempt that provably wrote nothing is removed.
                if (result is SecurityResult.Failure && createdAlias) {
                    val persisted = if (storageAttempted) {
                        when (val state = try {
                            file.read()
                        } catch (_: Exception) {
                            failure(SecurityError.STORAGE_FAILURE)
                        }) {
                            is SecurityResult.Failure -> true
                            is SecurityResult.Success -> (state.value != null).also { state.value?.fill(0) }
                        }
                    } else {
                        false
                    }
                    if (!persisted) discardAlias(file, keyProvider, keyProfileId)
                }
                // With the record written, or the alias discarded, nothing is left unsealed.
                if (result is SecurityResult.Success && !replacing) file.clearUnsealedAliasMark()
            } finally {
                cleanup()
            }
            return result
        }

        @Synchronized
        override fun close() {
            if (finished) return
            finished = true
            try {
                if (createdAlias) discardAlias(file, keyProvider, keyProfileId)
            } finally {
                cleanup()
            }
        }

        override fun toString(): String = "PendingRingWrite(<redacted>)"

        private fun cleanup() {
            cleanupRing { prepared.close() }
            payload.close()
            header.fill(0)
            entries.forEach { it.wipe() }
            cleanupRing { reservation?.close() }
        }
    }
}

private fun cleanupRing(action: () -> Unit) {
    try {
        action()
    } catch (_: Exception) {
        // Cleanup must not prevent later wiping or reservation release.
    }
}

/** Deletes an alias that sealed nothing; the mark stays if the Keystore could not delete it. */
private fun discardAlias(file: KeyRingFile, keyProvider: AeadKeyProvider, keyProfileId: ProfileId) = cleanupRing {
    if (keyProvider.deleteKey(keyProfileId) is SecurityResult.Success) file.clearUnsealedAliasMark()
}

/** Redacted owner of one secret buffer, wiped on close. */
private class WipedBytes(private var bytes: ByteArray?) : AutoCloseable {
    @Synchronized
    fun <T> useBorrowed(block: (ByteArray) -> SecurityResult<T>): SecurityResult<T> {
        val current = bytes ?: return failure(SecurityError.CLOSED)
        return block(current)
    }

    @Synchronized
    override fun close() {
        bytes?.fill(0)
        bytes = null
    }

    override fun toString(): String = "WipedBytes(<redacted>)"
}
