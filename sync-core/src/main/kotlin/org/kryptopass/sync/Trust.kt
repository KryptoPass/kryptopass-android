package org.kryptopass.sync

import java.util.TreeMap
import okio.ByteString
import org.kryptopass.core.protocol.DeviceIdDigest

/** Largest detached OpenPGP signature of a statement. */
const val SYNC_MAX_KEY_SIGNATURE_BYTES = 8 * 1024

/** Most certificates and revocations one side sends in a round. */
const val SYNC_MAX_STATEMENTS = 1_024

private val certificateDomain = "org.kryptopass.sync.device\u0000".toByteArray(Charsets.US_ASCII)
private val revocationDomain = "org.kryptopass.sync.device-revocation\u0000".toByteArray(Charsets.US_ASCII)

/**
 * "This device writes in the name of [key]", signed by [key].
 *
 * A paired device is trusted to carry objects, never to vouch for them. An OpenPGP key certifies each
 * device that writes in its name, and the device signs its own certificate, so holding one also proves
 * holding the key (contract, §4).
 */
data class Certificate(
    val device: SyncPublicIdentity,
    /** Primary fingerprint of the key that certifies. */
    val key: ByteString,
    /** Only to show it; its author chooses it. */
    val createdAtMillis: Long,
    /** Detached OpenPGP signature over [message]. */
    val signature: ByteString,
) {
    init {
        checkStatement(key, createdAtMillis, signature)
    }

    override fun toString(): String = "Certificate([redacted])"

    companion object {
        /** What the key signs. */
        fun message(device: SyncPublicIdentity, key: ByteString, createdAtMillis: Long): ByteArray {
            val out = Canonical(certificateDomain)
            out.raw(device.signingPublicKey)
            out.raw(device.staticPublicKey)
            out.bytes8(key)
            out.u64(createdAtMillis)
            return out.finish()
        }
    }
}

/** [key] takes back what it certified about a device, for good. */
data class Revocation(
    val device: ByteString,
    val key: ByteString,
    val createdAtMillis: Long,
    val signature: ByteString,
) {
    init {
        if (device.size != 32) throw SyncException(SyncError.INVALID_OBJECT)
        checkStatement(key, createdAtMillis, signature)
    }

    override fun toString(): String = "Revocation([redacted])"

    companion object {
        /** What the key signs. */
        fun message(device: ByteString, key: ByteString, createdAtMillis: Long): ByteArray {
            val out = Canonical(revocationDomain)
            out.raw(device)
            out.bytes8(key)
            out.u64(createdAtMillis)
            return out.finish()
        }
    }
}

private fun checkStatement(key: ByteString, createdAtMillis: Long, signature: ByteString) {
    if (!validFingerprint(key) || createdAtMillis < 0 || signature.size !in 1..SYNC_MAX_KEY_SIGNATURE_BYTES) {
        throw SyncException(SyncError.INVALID_OBJECT)
    }
}

/** Certificates and revocations together. */
data class Statements(
    val certificates: List<Certificate> = emptyList(),
    val revocations: List<Revocation> = emptyList(),
) {
    val size: Int get() = certificates.size + revocations.size

    fun isEmpty(): Boolean = size == 0

    /**
     * What is new here compared with [known] and signed by the key it names. The rest is dropped: a
     * peer may send statements of keys this device does not have.
     */
    fun verifiedNews(known: Statements, keys: KeyTrust): Statements {
        val certified = known.certificates.mapTo(HashSet()) { it.device.deviceId to it.key }
        val takenBack = known.revocations.mapTo(HashSet()) { it.device to it.key }
        val newCertificates = ArrayList<Certificate>()
        for (statement in certificates) {
            val id = statement.device.deviceId to statement.key
            if (id in certified) continue
            val message = Certificate.message(statement.device, statement.key, statement.createdAtMillis)
            if (keys.verify(statement.key, message, statement.signature)) {
                certified += id
                newCertificates += statement
            }
        }
        val newRevocations = ArrayList<Revocation>()
        for (statement in revocations) {
            val id = statement.device to statement.key
            if (id in takenBack) continue
            val message = Revocation.message(statement.device, statement.key, statement.createdAtMillis)
            if (keys.verify(statement.key, message, statement.signature)) {
                takenBack += id
                newRevocations += statement
            }
        }
        return Statements(newCertificates, newRevocations)
    }

    override fun toString(): String = "Statements(certificates=${certificates.size}, revocations=${revocations.size})"
}

/** What this device's keyring says about the OpenPGP keys that certify devices. */
interface KeyTrust {
    /** Whether [signature] is a detached signature of [message] by [key]; false if the key is not here. */
    fun verify(key: ByteString, message: ByteArray, signature: ByteString): Boolean

    /** Whether the key itself is revoked. */
    fun isRevoked(key: ByteString): Boolean

    /** Whether new records of this key are wanted: its secret is here, or its owner was accepted. */
    fun isAccepted(key: ByteString): Boolean
}

/** Why an object is set aside. The numbers and codes are the contract's. */
enum class Reason(val stored: Int, val code: String) {
    AUTHOR_UNCERTIFIED(1, "author-uncertified"),
    KEY_NOT_ACCEPTED(2, "key-not-accepted"),
    NO_PERMISSION(3, "no-permission"),
    AUTHOR_REVOKED(4, "author-revoked"),
    RECORD_UNKNOWN(5, "record-unknown"),
    PARENT_SET_ASIDE(6, "parent-set-aside"),
    ;

    companion object {
        fun fromStored(value: Int): Reason? = values().firstOrNull { it.stored == value }
    }
}

/** What an author may do with a record. */
internal sealed class Permission {
    object Granted : Permission()

    /** It could, but its certificate was taken back: only what others vouch for counts. */
    object Revoked : Permission()

    data class Refused(val reason: Reason) : Permission()
}

/** Who may write what, from verified [Statements]. */
class Authority private constructor(
    private val devices: Map<ByteString, Standing>,
    private val accepted: Set<ByteString>,
) {
    /** The keys that certified a device, and whether each took it back. */
    private class Standing(val identity: SyncPublicIdentity, val keys: MutableMap<ByteString, Boolean>)

    /** Nobody may write. */
    constructor() : this(emptyMap(), emptySet())

    /** The public keys of a device some key certified, even if it was taken back. */
    fun identity(device: ByteString): SyncPublicIdentity? = devices[device]?.identity

    /** Whether [key] certifies the device and has not taken it back. */
    fun isCertified(device: ByteString, key: ByteString): Boolean = devices[device]?.keys?.get(key) == false

    /** Whether every key that certified the device took it back. */
    fun isRevoked(device: ByteString): Boolean = devices[device]?.keys?.values?.all { it } == true

    /** Whether [author] may write on top of something encrypted to [recipients]. */
    internal fun mayWrite(author: ByteString, recipients: List<ByteString>): Permission {
        val standing = devices[author] ?: return Permission.Refused(Reason.AUTHOR_UNCERTIFIED)
        var found: Permission = Permission.Refused(Reason.NO_PERMISSION)
        for (key in recipients) {
            when (standing.keys[key]) {
                false -> return Permission.Granted
                true -> found = Permission.Revoked
                null -> Unit
            }
        }
        return found
    }

    /** Whether [author] may create a record: one of its keys must also be accepted here. */
    internal fun mayStart(author: ByteString, recipients: List<ByteString>): Permission {
        val writes = mayWrite(author, recipients)
        if (writes is Permission.Refused) return writes
        val starts = mayWrite(author, recipients.filter { it in accepted })
        return if (starts is Permission.Refused) Permission.Refused(Reason.KEY_NOT_ACCEPTED) else starts
    }

    companion object {
        fun of(statements: Statements, keys: KeyTrust): Authority {
            val devices = HashMap<ByteString, Standing>()
            val accepted = HashSet<ByteString>()
            val revokedKeys = HashMap<ByteString, Boolean>()
            val takenBack = statements.revocations.mapTo(HashSet()) { it.device to it.key }
            for (certificate in statements.certificates) {
                val key = certificate.key
                val revoked = revokedKeys.getOrPut(key) {
                    if (keys.isAccepted(key)) accepted += key
                    keys.isRevoked(key)
                }
                val device = certificate.device.deviceId
                devices.getOrPut(device) { Standing(certificate.device, TreeMap(UNSIGNED_BYTES)) }
                    .keys[key] = revoked || (device to key) in takenBack
            }
            return Authority(devices, accepted)
        }
    }
}

/** The identity a certificate names by its two public keys. */
internal fun certifiedIdentity(signingPublicKey: ByteString, staticPublicKey: ByteString): SyncPublicIdentity {
    if (signingPublicKey.size != 32) throw SyncException(SyncError.INVALID_OBJECT)
    return SyncPublicIdentity(
        ByteString.of(*DeviceIdDigest.of(signingPublicKey.toByteArray())), signingPublicKey, staticPublicKey,
    )
}

/** What this device signs again when it takes back a certificate. */
class Endorsements(val versions: List<Version>, val deletions: List<Deletion>)

/**
 * Signs again, as this device, what [store] has from the device [revocation] names under its key, so
 * the others keep accepting it: a revoked device's changes need someone to vouch for them. Each version
 * is a child with the same content; each mark replaces the other one.
 */
fun endorse(store: SyncStore, revocation: Revocation, identity: SyncIdentity, nowMillis: Long): Endorsements {
    val index = store.index()
    val superseded = index.versions.flatMapTo(HashSet()) { it.parents }
    val versions = index.versions
        .filter { it.author == revocation.device && revocation.key in it.recipients && it.versionId !in superseded }
        .map { meta ->
            val version = store.version(meta.versionId) ?: throw SyncException(SyncError.INVALID_STORE)
            Version.sign(
                version.recordKind, version.recordId, freshId(), listOf(version.asParent()),
                Clock.next(nowMillis, listOf(version.clock)), version.recipients, version.state,
                version.contentHash, version.attachments, identity,
            )
        }
    val deletions = index.deletions
        .filter { it.author == revocation.device && revocation.key in it.recipients }
        .map { meta ->
            val mark = store.deletion(meta.recordId) ?: throw SyncException(SyncError.INVALID_STORE)
            Deletion.sign(
                mark.recordKind, mark.recordId, Clock.next(nowMillis, listOf(mark.clock)), mark.recipients, identity,
            )
        }
    return Endorsements(versions, deletions)
}
