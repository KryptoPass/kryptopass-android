package org.kryptopass.sync

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import okio.ByteString
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.bouncycastle.math.ec.rfc7748.X25519
import org.kryptopass.core.protocol.DeviceIdDigest

const val SYNC_MAX_PARENTS = 16
const val SYNC_MAX_RECIPIENTS = 32
const val SYNC_MAX_ATTACHMENTS = 16
const val SYNC_MAX_STATE_BYTES = 256 * 1024
const val SYNC_MAX_BLOB_BYTES = 2 * 1024 * 1024 + 256 * 1024
// Maximum heads in one streamed manifest page; 256 fixed-size heads fit one payload.
const val SYNC_MANIFEST_PAGE_HEADS = 256
const val SYNC_MAX_OBJECTS_PER_BATCH = 32
const val SYNC_MAX_BATCH_BYTES = 8 * 1024 * 1024
const val SYNC_MAX_OBJECTS = 10_000

private const val SYNC_ID_BYTES = 16
private const val SYNC_DIGEST_BYTES = 32
private const val SYNC_SIGNATURE_BYTES = 64
private const val FORMAT = 1

private val versionDomain = "org.kryptopass.sync.version\u0000".toByteArray(StandardCharsets.US_ASCII)
private val deletionDomain = "org.kryptopass.sync.deletion\u0000".toByteArray(StandardCharsets.US_ASCII)
private val objectDomain = "org.kryptopass.sync.object\u0000".toByteArray(StandardCharsets.US_ASCII)

/** Fixed error codes contain no peer-provided values or provider exceptions. */
enum class SyncError {
    STORAGE,
    INVALID_STORE,
    INVALID_OBJECT,
    INVALID_SIGNATURE,
    UNKNOWN_AUTHOR,
    MISSING_PARENT,
    CROSS_RECORD_PARENT,
    CYCLE,
    MISSING_BLOB,
    COLLISION,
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

/** What a record is. */
enum class RecordKind(val wire: Int) {
    ITEM(1),
    FOLDER(2),
    ;

    companion object {
        fun fromWire(value: Int): RecordKind? = values().firstOrNull { it.wire == value }
    }
}

/** Hybrid logical clock: later than every parent's. Only a hint for preselecting a conflict side. */
data class Clock(val millis: Long, val counter: Int) : Comparable<Clock> {
    override fun compareTo(other: Clock): Int {
        val byMillis = java.lang.Long.compareUnsigned(millis, other.millis)
        return if (byMillis != 0) byMillis else Integer.compareUnsigned(counter, other.counter)
    }

    companion object {
        /** The clock of a version written at [nowMillis] on top of versions with clocks [parents]. */
        fun next(nowMillis: Long, parents: Iterable<Clock>): Clock {
            val latest = parents.maxOrNull()
            return if (latest != null && java.lang.Long.compareUnsigned(latest.millis, nowMillis) >= 0) {
                Clock(latest.millis, if (latest.counter == -1) -1 else latest.counter + 1)
            } else {
                Clock(nowMillis, 0)
            }
        }
    }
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
            DeviceIdDigest.of(publicKey)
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

    /**
     * The key that signed already stored history. A source may keep the public key of an author it
     * no longer trusts so old versions stay verifiable; such an author never passes [lookup].
     */
    fun lookupHistory(deviceId: ByteString): SyncPublicIdentity? = lookup(deviceId)
}

/** An immutable, signed version of an item or folder. */
class Version(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val versionId: ByteString,
    parents: List<ByteString>,
    val author: ByteString,
    val clock: Clock,
    recipients: List<ByteString>,
    val state: ByteString,
    /** SHA-256 of the encrypted content; items only. */
    val contentHash: ByteString?,
    attachments: List<ByteString>,
    val signature: ByteString,
) {
    val parents: List<ByteString> = Collections.unmodifiableList(ArrayList(parents))
    val recipients: List<ByteString> = Collections.unmodifiableList(ArrayList(recipients))
    val attachments: List<ByteString> = Collections.unmodifiableList(ArrayList(attachments))

    init {
        validate()
    }

    /** Every blob this version needs: its content, then its attachments. */
    fun blobs(): List<ByteString> = listOfNotNull(contentHash) + attachments

    /** The exact bytes the Ed25519 signature covers. */
    fun canonicalBytes(): ByteArray {
        validate()
        val out = Canonical(versionDomain)
        out.u8(recordKind.wire)
        out.raw(recordId)
        out.raw(versionId)
        out.count(parents.size)
        parents.forEach(out::raw)
        out.raw(author)
        out.clock(clock)
        out.count(recipients.size)
        recipients.forEach(out::bytes8)
        out.bytes32(state)
        if (contentHash != null) out.bytes8(contentHash) else out.u8(0)
        out.count(attachments.size)
        attachments.forEach(out::raw)
        return out.finish()
    }

    /** The digest that names this exact signed object. */
    fun hash(): ByteString = objectHash(canonicalBytes(), signature)

    /** Checks the fields and that [author] signed them. */
    fun verify(author: SyncPublicIdentity) {
        verifySignature(author, this.author, canonicalBytes(), signature)
    }

    /**
     * Checks the fields, and the signature when the author's keys are known. The author only orders
     * history for Sync: the content is protected by its OpenPGP encryption, and the batch arrives over
     * an authenticated session with a trusted device.
     */
    fun verifyKnown(author: SyncPublicIdentity?) {
        if (author != null) verify(author) else validate()
    }

    internal fun validate() {
        val contentMatchesKind = (recordKind == RecordKind.ITEM) == (contentHash != null)
        if (!validId(recordId) || !validId(versionId) || author.size != SYNC_DIGEST_BYTES ||
            signature.size != SYNC_SIGNATURE_BYTES || parents.any { !validId(it) } || versionId in parents ||
            !strictlyAscending(parents) || !strictlyAscending(recipients) || !strictlyAscending(attachments) ||
            recipients.isEmpty() || recipients.any { !validFingerprint(it) } ||
            attachments.any { it.size != SYNC_DIGEST_BYTES } || state.size == 0 || !contentMatchesKind ||
            (contentHash != null && contentHash.size != SYNC_DIGEST_BYTES)
        ) {
            throw SyncException(SyncError.INVALID_OBJECT)
        }
        if (parents.size > SYNC_MAX_PARENTS || recipients.size > SYNC_MAX_RECIPIENTS ||
            attachments.size > SYNC_MAX_ATTACHMENTS || state.size > SYNC_MAX_STATE_BYTES
        ) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
    }

    override fun equals(other: Any?): Boolean = other is Version && hash() == other.hash()

    override fun hashCode(): Int = versionId.hashCode()

    override fun toString(): String = "Version([redacted])"

    companion object {
        /** Sorts the lists, checks every field, signs and verifies the result. */
        fun sign(
            recordKind: RecordKind,
            recordId: ByteString,
            versionId: ByteString,
            parents: List<ByteString>,
            clock: Clock,
            recipients: List<ByteString>,
            state: ByteString,
            contentHash: ByteString?,
            attachments: List<ByteString>,
            identity: SyncIdentity,
        ): Version {
            val public = identity.publicIdentity
            val unsigned = Version(
                recordKind, recordId, versionId, parents.sortedWith(UNSIGNED_BYTES), public.deviceId, clock,
                recipients.sortedWith(UNSIGNED_BYTES), state, contentHash, attachments.sortedWith(UNSIGNED_BYTES),
                ByteString.of(*ByteArray(SYNC_SIGNATURE_BYTES)),
            )
            val signature = signBytes(identity, unsigned.canonicalBytes())
            return Version(
                recordKind, recordId, versionId, unsigned.parents, public.deviceId, clock,
                unsigned.recipients, state, contentHash, unsigned.attachments, signature,
            ).also { it.verify(public) }
        }
    }
}

/** A signed mark that a record was deleted for good; it only stops old versions bringing it back. */
class Deletion(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val author: ByteString,
    val clock: Clock,
    recipients: List<ByteString>,
    val signature: ByteString,
) {
    val recipients: List<ByteString> = Collections.unmodifiableList(ArrayList(recipients))

    init {
        validate()
    }

    fun canonicalBytes(): ByteArray {
        validate()
        val out = Canonical(deletionDomain)
        out.u8(recordKind.wire)
        out.raw(recordId)
        out.raw(author)
        out.clock(clock)
        out.count(recipients.size)
        recipients.forEach(out::bytes8)
        return out.finish()
    }

    fun hash(): ByteString = objectHash(canonicalBytes(), signature)

    fun verify(author: SyncPublicIdentity) {
        verifySignature(author, this.author, canonicalBytes(), signature)
    }

    /** Like [Version.verifyKnown]. */
    fun verifyKnown(author: SyncPublicIdentity?) {
        if (author != null) verify(author) else validate()
    }

    internal fun validate() {
        if (!validId(recordId) || author.size != SYNC_DIGEST_BYTES || signature.size != SYNC_SIGNATURE_BYTES ||
            recipients.isEmpty() || !strictlyAscending(recipients) || recipients.any { !validFingerprint(it) }
        ) {
            throw SyncException(SyncError.INVALID_OBJECT)
        }
        if (recipients.size > SYNC_MAX_RECIPIENTS) throw SyncException(SyncError.LIMIT_EXCEEDED)
    }

    override fun toString(): String = "Deletion([redacted])"

    companion object {
        fun sign(
            recordKind: RecordKind,
            recordId: ByteString,
            clock: Clock,
            recipients: List<ByteString>,
            identity: SyncIdentity,
        ): Deletion {
            val public = identity.publicIdentity
            val sorted = recipients.distinct().sortedWith(UNSIGNED_BYTES)
            val unsigned = Deletion(
                recordKind, recordId, public.deviceId, clock, sorted,
                ByteString.of(*ByteArray(SYNC_SIGNATURE_BYTES)),
            )
            val signature = signBytes(identity, unsigned.canonicalBytes())
            return Deletion(recordKind, recordId, public.deviceId, clock, sorted, signature)
                .also { it.verify(public) }
        }
    }
}

/** One entry of a manifest: a version head, or a deletion mark when [versionId] is null. */
data class Head(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val versionId: ByteString?,
    val objectHash: ByteString,
) {
    override fun toString(): String = "Head([redacted])"
}

/** The name of a blob: the SHA-256 of its encrypted bytes. */
fun blobHash(blob: ByteString): ByteString {
    val digest = sha256Digest()
    digest.update(blob.toByteArray())
    return ByteString.of(*digest.digest())
}

/** Unsigned byte order, the order of every sorted list in the canonical bytes. */
val UNSIGNED_BYTES: Comparator<ByteString> = Comparator(::compareUnsigned)

private fun validId(id: ByteString) = id.size == SYNC_ID_BYTES && !isZero(id)

private fun validFingerprint(key: ByteString) = (key.size == 20 || key.size == 32) && !isZero(key)

private fun strictlyAscending(values: List<ByteString>): Boolean =
    (1 until values.size).all { compareUnsigned(values[it - 1], values[it]) < 0 }

private fun objectHash(canonical: ByteArray, signature: ByteString): ByteString {
    val digest = sha256Digest()
    digest.update(objectDomain)
    digest.update(canonical)
    digest.update(signature.toByteArray())
    return ByteString.of(*digest.digest())
}

private fun signBytes(identity: SyncIdentity, canonical: ByteArray): ByteString {
    val bytes = try {
        identity.sign(canonical.copyOf())
    } catch (_: Exception) {
        throw SyncException(SyncError.SIGNING_FAILED)
    }
    if (bytes.size != SYNC_SIGNATURE_BYTES) throw SyncException(SyncError.SIGNING_FAILED)
    return ByteString.of(*bytes)
}

private fun verifySignature(author: SyncPublicIdentity, claimed: ByteString, message: ByteArray, signature: ByteString) {
    author.validate()
    if (author.deviceId != claimed) throw SyncException(SyncError.INVALID_SIGNATURE)
    val publicKey = author.signingPublicKey.toByteArray()
    val signatureBytes = signature.toByteArray()
    val valid = try {
        Ed25519.validatePublicKeyFull(publicKey, 0) &&
            Ed25519.verify(signatureBytes, 0, publicKey, 0, message, 0, message.size)
    } catch (_: Exception) {
        false
    }
    if (!valid) throw SyncException(SyncError.INVALID_SIGNATURE)
}

/** Big-endian: lists carry a u16 count, fingerprints and optional hashes a u8 length, the state a u32 one. */
private class Canonical(domain: ByteArray) {
    private val out = java.io.ByteArrayOutputStream(512)

    init {
        out.write(domain)
        out.write(FORMAT ushr 8)
        out.write(FORMAT and 0xff)
    }

    fun u8(value: Int) = out.write(value)

    fun raw(value: ByteString) = value.write(out)

    fun count(value: Int) {
        out.write(value ushr 8)
        out.write(value and 0xff)
    }

    fun clock(clock: Clock) {
        for (shift in 56 downTo 0 step 8) out.write(((clock.millis ushr shift) and 0xff).toInt())
        for (shift in 24 downTo 0 step 8) out.write((clock.counter ushr shift) and 0xff)
    }

    fun bytes8(value: ByteString) {
        out.write(value.size)
        value.write(out)
    }

    fun bytes32(value: ByteString) {
        for (shift in 24 downTo 0 step 8) out.write((value.size ushr shift) and 0xff)
        value.write(out)
    }

    fun finish(): ByteArray = out.toByteArray()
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

private fun sha256Digest(): MessageDigest = try {
    MessageDigest.getInstance("SHA-256")
} catch (_: Exception) {
    throw SyncException(SyncError.SIGNING_FAILED)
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

