package org.kryptopass.sync

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import okio.ByteString
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.bouncycastle.math.ec.rfc7748.X25519
import org.kryptopass.core.protocol.PairingCrypto

const val SYNC_MAX_PARENTS = 16
const val SYNC_MAX_HEADS = 16
// Maximum heads in one streamed manifest page; 256 fixed-size heads fit one payload.
const val SYNC_MANIFEST_PAGE_HEADS = 256
const val SYNC_MAX_REVISIONS_PER_BATCH = 32
const val SYNC_MAX_BATCH_BYTES = 8 * 1024 * 1024
const val SYNC_MAX_CIPHERTEXT_BYTES = 2 * 1024 * 1024
const val SYNC_MAX_LEDGER_REVISIONS = 10_000
const val SYNC_MAX_LEDGER_CIPHERTEXT_BYTES = 64 * 1024 * 1024

private const val SYNC_ID_BYTES = 16
private const val SYNC_DIGEST_BYTES = 32
private const val SYNC_SIGNATURE_BYTES = 64
private const val REVISION_VERSION = 1

private val revisionDomain =
    "org.kryptopass.sync-revision.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
private val objectDomain =
    "org.kryptopass.sync-object.v1\u0000".toByteArray(StandardCharsets.US_ASCII)

/** Fixed error codes contain no peer-provided values or provider exceptions. */
enum class SyncError {
    STORAGE,
    INVALID_LEDGER,
    VAULT_MISMATCH,
    INVALID_REVISION,
    INVALID_SIGNATURE,
    UNKNOWN_AUTHOR,
    MISSING_PARENT,
    CROSS_RECORD_PARENT,
    SELF_PARENT,
    CYCLE,
    REVISION_ID_COLLISION,
    HEAD_CONFLICT,
    LIMIT_EXCEEDED,
    ENCODE,
    DECODE,
    ALLOCATION,
    RANDOMNESS,
    SIGNING_FAILED,
    ;

    override fun toString(): String = "SyncError([redacted])"
}

/** Diagnostics contain a fixed code and source stack only, never provider causes or object data. */
class SyncException(val code: SyncError) : RuntimeException("KryptoPass sync failure: ${code.name}", null) {
    override fun toString(): String = "SyncException(code=${code.name}, payload=[redacted])"
}

/** The signed operation represented by an immutable revision. */
enum class Operation(internal val wireValue: Int) {
    WRITE(1),
    DELETE(2),
}

/** Public device identity used for author binding and Ed25519 verification. */
class SyncPublicIdentity(
    deviceId: ByteString,
    signingPublicKey: ByteString,
    staticPublicKey: ByteString,
) {
    val deviceId: ByteString = deviceId
    val signingPublicKey: ByteString = signingPublicKey
    val staticPublicKey: ByteString = staticPublicKey

    init {
        validate()
    }

    internal fun validate() {
        if (deviceId.size != SYNC_DIGEST_BYTES ||
            signingPublicKey.size != SYNC_DIGEST_BYTES ||
            staticPublicKey.size != SYNC_DIGEST_BYTES ||
            isZero(deviceId) || isZero(signingPublicKey) || isZero(staticPublicKey)
        ) {
            throw SyncException(SyncError.INVALID_SIGNATURE)
        }

        val publicKey = signingPublicKey.toByteArray()
        val suppliedId = deviceId.toByteArray()
        val staticKey = staticPublicKey.toByteArray()
        val derivedId = try {
            if (!Ed25519.validatePublicKeyFull(publicKey, 0)) {
                throw SyncException(SyncError.INVALID_SIGNATURE)
            }
            PairingCrypto.deviceId(publicKey)
        } catch (error: SyncException) {
            throw error
        } catch (_: Exception) {
            throw SyncException(SyncError.INVALID_SIGNATURE)
        }
        val matches = MessageDigest.isEqual(suppliedId, derivedId)
        val probe = ByteArray(SYNC_DIGEST_BYTES) { 0x5a }
        val agreement = ByteArray(SYNC_DIGEST_BYTES)
        val contributory = try {
            X25519.calculateAgreement(probe, 0, staticKey, 0, agreement, 0) && !isZero(agreement)
        } catch (_: Exception) {
            false
        }
        derivedId.fill(0)
        suppliedId.fill(0)
        publicKey.fill(0)
        staticKey.fill(0)
        probe.fill(0)
        agreement.fill(0)
        if (!matches || !contributory) throw SyncException(SyncError.INVALID_SIGNATURE)
    }

    override fun equals(other: Any?): Boolean =
        other is SyncPublicIdentity &&
            deviceId == other.deviceId &&
            signingPublicKey == other.signingPublicKey &&
            staticPublicKey == other.staticPublicKey

    override fun hashCode(): Int =
        31 * (31 * deviceId.hashCode() + signingPublicKey.hashCode()) + staticPublicKey.hashCode()

    override fun toString(): String = "SyncPublicIdentity([redacted])"
}

/** Signing boundary for a caller-owned identity. This model never stores private keys. */
interface SyncIdentity {
    val publicIdentity: SyncPublicIdentity

    /** Receives a disposable message copy and returns signature bytes owned by the implementation. */
    fun sign(message: ByteArray): ByteArray
}

/** Explicit author trust lookup. A missing identity never becomes trusted through parsing. */
fun interface TrustSource {
    fun lookup(deviceId: ByteString): SyncPublicIdentity?
}

/** Immutable signed ciphertext revision with sorted, unique causal parents. */
class Revision(
    vaultId: ByteString,
    recordId: ByteString,
    revisionId: ByteString,
    parentRevisionIds: List<ByteString>,
    authorDeviceId: ByteString,
    operation: Operation,
    ciphertext: ByteString,
    contentHash: ByteString,
    signature: ByteString,
) {
    val vaultId: ByteString = vaultId
    val recordId: ByteString = recordId
    val revisionId: ByteString = revisionId
    val parentRevisionIds: List<ByteString> = immutableParents(parentRevisionIds)
    val authorDeviceId: ByteString = authorDeviceId
    val operation: Operation = operation
    val ciphertext: ByteString = ciphertext
    val contentHash: ByteString = contentHash
    val signature: ByteString = signature

    init {
        validateFields()
    }

    /** Returns the exact canonical byte sequence covered by the Ed25519 signature. */
    fun canonicalBytes(): ByteArray {
        validateFields()
        var size = revisionDomain.size
        size = checkedAdd(size, 2 + (SYNC_ID_BYTES * 3) + 2)
        size = checkedAdd(size, checkedMultiply(parentRevisionIds.size, SYNC_ID_BYTES))
        size = checkedAdd(size, SYNC_DIGEST_BYTES + 1 + 4)
        size = checkedAdd(size, ciphertext.size)
        size = checkedAdd(size, SYNC_DIGEST_BYTES)

        val bytes = try {
            ByteArray(size)
        } catch (_: OutOfMemoryError) {
            throw SyncException(SyncError.ALLOCATION)
        }
        var offset = 0
        offset = copyInto(revisionDomain, bytes, offset)
        bytes[offset++] = ((REVISION_VERSION ushr 8) and 0xff).toByte()
        bytes[offset++] = (REVISION_VERSION and 0xff).toByte()
        offset = copyInto(vaultId, bytes, offset)
        offset = copyInto(recordId, bytes, offset)
        offset = copyInto(revisionId, bytes, offset)
        val parentCount = parentRevisionIds.size
        bytes[offset++] = ((parentCount ushr 8) and 0xff).toByte()
        bytes[offset++] = (parentCount and 0xff).toByte()
        for (parent in parentRevisionIds) offset = copyInto(parent, bytes, offset)
        offset = copyInto(authorDeviceId, bytes, offset)
        bytes[offset++] = operation.wireValue.toByte()
        val ciphertextSize = ciphertext.size
        bytes[offset++] = ((ciphertextSize ushr 24) and 0xff).toByte()
        bytes[offset++] = ((ciphertextSize ushr 16) and 0xff).toByte()
        bytes[offset++] = ((ciphertextSize ushr 8) and 0xff).toByte()
        bytes[offset++] = (ciphertextSize and 0xff).toByte()
        offset = copyInto(ciphertext, bytes, offset)
        offset = copyInto(contentHash, bytes, offset)
        check(offset == bytes.size)
        return bytes
    }

    /** Returns the SHA-256 immutable-object digest, including the signature. */
    fun objectHash(): ByteString {
        val digest = sha256Digest()
        digest.update(objectDomain)
        digest.update(canonicalBytes())
        digest.update(signature.toByteArray())
        return ByteString.of(*digest.digest())
    }

    /** Alias matching the Rust model's method name. */
    fun hash(): ByteString = objectHash()

    /** Revalidates the author binding, content hash, public key, and strict Ed25519 signature. */
    fun verify(author: SyncPublicIdentity) {
        validateFields()
        author.validate()
        if (author.deviceId != authorDeviceId) throw SyncException(SyncError.INVALID_SIGNATURE)

        val publicKey = author.signingPublicKey.toByteArray()
        val signatureBytes = signature.toByteArray()
        val message = canonicalBytes()
        val valid = try {
            Ed25519.validatePublicKeyFull(publicKey, 0) &&
                Ed25519.verify(
                    signatureBytes,
                    0,
                    publicKey,
                    0,
                    message,
                    0,
                    message.size,
                )
        } catch (_: Exception) {
            false
        } finally {
            publicKey.fill(0)
            signatureBytes.fill(0)
            message.fill(0)
        }
        if (!valid) throw SyncException(SyncError.INVALID_SIGNATURE)
    }

    internal fun validate() = validateFields()

    private fun validateFields() {
        if (vaultId.size != SYNC_ID_BYTES ||
            recordId.size != SYNC_ID_BYTES ||
            revisionId.size != SYNC_ID_BYTES ||
            isZero(vaultId) || isZero(recordId) || isZero(revisionId) ||
            authorDeviceId.size != SYNC_DIGEST_BYTES ||
            contentHash.size != SYNC_DIGEST_BYTES ||
            signature.size != SYNC_SIGNATURE_BYTES
        ) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
        if (parentRevisionIds.size > SYNC_MAX_PARENTS || ciphertext.size > SYNC_MAX_CIPHERTEXT_BYTES) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        var previous: ByteString? = null
        for (parent in parentRevisionIds) {
            if (parent.size != SYNC_ID_BYTES || isZero(parent)) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
            if (previous != null && compareUnsigned(previous, parent) >= 0) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
            previous = parent
        }
        when (operation) {
            Operation.WRITE -> if (ciphertext.size == 0) throw SyncException(SyncError.INVALID_REVISION)
            Operation.DELETE -> if (ciphertext.size != 0) throw SyncException(SyncError.INVALID_REVISION)
        }
        if (contentHash != contentDigest(ciphertext)) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is Revision &&
            vaultId == other.vaultId &&
            recordId == other.recordId &&
            revisionId == other.revisionId &&
            parentRevisionIds == other.parentRevisionIds &&
            authorDeviceId == other.authorDeviceId &&
            operation == other.operation &&
            ciphertext == other.ciphertext &&
            contentHash == other.contentHash &&
            signature == other.signature

    override fun hashCode(): Int {
        var result = vaultId.hashCode()
        result = 31 * result + recordId.hashCode()
        result = 31 * result + revisionId.hashCode()
        result = 31 * result + parentRevisionIds.hashCode()
        result = 31 * result + authorDeviceId.hashCode()
        result = 31 * result + operation.hashCode()
        result = 31 * result + ciphertext.hashCode()
        result = 31 * result + contentHash.hashCode()
        result = 31 * result + signature.hashCode()
        return result
    }

    override fun toString(): String = "Revision([redacted])"

    companion object {
        /** Sorts parents by unsigned byte order, signs canonical bytes, and verifies the result. */
        fun sign(
            vaultId: ByteString,
            recordId: ByteString,
            revisionId: ByteString,
            parents: List<ByteString>,
            operation: Operation,
            ciphertext: ByteString,
            identity: SyncIdentity,
        ): Revision {
            if (parents.size > SYNC_MAX_PARENTS || ciphertext.size > SYNC_MAX_CIPHERTEXT_BYTES) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val parentSnapshot = parents.toList().sortedWith(Comparator(::compareUnsigned))
            for (index in 1 until parentSnapshot.size) {
                if (parentSnapshot[index - 1] == parentSnapshot[index]) {
                    throw SyncException(SyncError.INVALID_REVISION)
                }
            }

            val publicIdentity = try {
                identity.publicIdentity
            } catch (_: Exception) {
                throw SyncException(SyncError.INVALID_SIGNATURE)
            }
            publicIdentity.validate()
            val unsigned = Revision(
                vaultId = vaultId,
                recordId = recordId,
                revisionId = revisionId,
                parentRevisionIds = parentSnapshot,
                authorDeviceId = publicIdentity.deviceId,
                operation = operation,
                ciphertext = ciphertext,
                contentHash = contentDigest(ciphertext),
                signature = ByteString.of(*ByteArray(SYNC_SIGNATURE_BYTES)),
            )
            val message = unsigned.canonicalBytes()
            val signingMessage = message.copyOf()
            val signatureBytes = try {
                identity.sign(signingMessage)
            } catch (_: Exception) {
                throw SyncException(SyncError.SIGNING_FAILED)
            } finally {
                signingMessage.fill(0)
                message.fill(0)
            }
            if (signatureBytes.size != SYNC_SIGNATURE_BYTES) {
                throw SyncException(SyncError.SIGNING_FAILED)
            }

            val revision = Revision(
                vaultId = vaultId,
                recordId = recordId,
                revisionId = revisionId,
                parentRevisionIds = parentSnapshot,
                authorDeviceId = publicIdentity.deviceId,
                operation = operation,
                ciphertext = ciphertext,
                contentHash = unsigned.contentHash,
                signature = ByteString.of(*signatureBytes),
            )
            revision.verify(publicIdentity)
            return revision
        }
    }
}

/** One causal record head advertised by a manifest. */
class RevisionHead(recordId: ByteString, revisionId: ByteString, revisionHash: ByteString) {
    val recordId: ByteString = recordId
    val revisionId: ByteString = revisionId
    val revisionHash: ByteString = revisionHash

    init {
        if (this.recordId.size != SYNC_ID_BYTES || isZero(this.recordId) ||
            this.revisionId.size != SYNC_ID_BYTES || isZero(this.revisionId) ||
            this.revisionHash.size != SYNC_DIGEST_BYTES
        ) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is RevisionHead && recordId == other.recordId &&
            revisionId == other.revisionId && revisionHash == other.revisionHash

    override fun hashCode(): Int = 31 * (31 * recordId.hashCode() + revisionId.hashCode()) + revisionHash.hashCode()

    override fun toString(): String = "RevisionHead([redacted])"
}

/** Bounded batch bound to one nonzero vault identifier. */
class RevisionBatch(vaultId: ByteString, revisions: List<Revision>) {
    val vaultId: ByteString = vaultId
    val revisions: List<Revision> = immutableRevisions(revisions)

    init {
        if (this.vaultId.size != SYNC_ID_BYTES || isZero(this.vaultId)) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
        if (this.revisions.size > SYNC_MAX_REVISIONS_PER_BATCH) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        if (this.revisions.any { it.vaultId != this.vaultId }) {
            throw SyncException(SyncError.VAULT_MISMATCH)
        }
    }

    override fun toString(): String = "RevisionBatch([redacted])"
}

/** Generates a nonzero random UUID v4 identifier. */
fun freshId(): ByteString {
    val bytes = ByteArray(SYNC_ID_BYTES)
    try {
        syncSecureRandom.nextBytes(bytes)
    } catch (_: Exception) {
        throw SyncException(SyncError.RANDOMNESS)
    }
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    if (isZero(bytes)) bytes[SYNC_ID_BYTES - 1] = 1
    return ByteString.of(*bytes)
}

private val syncSecureRandom: SecureRandom by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { SecureRandom() }

private fun contentDigest(ciphertext: ByteString): ByteString {
    val digest = sha256Digest()
    digest.update(ciphertext.toByteArray())
    return ByteString.of(*digest.digest())
}

private fun sha256Digest(): MessageDigest = try {
    MessageDigest.getInstance("SHA-256")
} catch (_: Exception) {
    throw SyncException(SyncError.SIGNING_FAILED)
}

private fun immutableParents(values: List<ByteString>): List<ByteString> {
    if (values.size > SYNC_MAX_PARENTS) throw SyncException(SyncError.LIMIT_EXCEEDED)
    return Collections.unmodifiableList(ArrayList(values))
}

private fun immutableRevisions(values: List<Revision>): List<Revision> {
    if (values.size > SYNC_MAX_REVISIONS_PER_BATCH) {
        throw SyncException(SyncError.LIMIT_EXCEEDED)
    }
    return Collections.unmodifiableList(ArrayList(values))
}

private fun isZero(value: ByteString): Boolean {
    for (index in 0 until value.size) if (value[index].toInt() != 0) return false
    return true
}

private fun isZero(value: ByteArray): Boolean {
    for (byte in value) if (byte.toInt() != 0) return false
    return true
}

private fun compareUnsigned(left: ByteString, right: ByteString): Int {
    val sharedSize = minOf(left.size, right.size)
    for (index in 0 until sharedSize) {
        val leftByte = left[index].toInt() and 0xff
        val rightByte = right[index].toInt() and 0xff
        if (leftByte != rightByte) return leftByte.compareTo(rightByte)
    }
    return left.size.compareTo(right.size)
}

private fun copyInto(source: ByteArray, destination: ByteArray, offset: Int): Int {
    source.copyInto(destination, destinationOffset = offset)
    return offset + source.size
}

private fun copyInto(source: ByteString, destination: ByteArray, offset: Int): Int {
    val bytes = source.toByteArray()
    bytes.copyInto(destination, destinationOffset = offset)
    bytes.fill(0)
    return offset + source.size
}

private fun checkedAdd(left: Int, right: Int): Int = try {
    Math.addExact(left, right)
} catch (_: ArithmeticException) {
    throw SyncException(SyncError.LIMIT_EXCEEDED)
}

private fun checkedMultiply(left: Int, right: Int): Int = try {
    Math.multiplyExact(left, right)
} catch (_: ArithmeticException) {
    throw SyncException(SyncError.LIMIT_EXCEEDED)
}
