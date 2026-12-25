package org.kryptopass.sync

import java.util.TreeMap
import okio.ByteString
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.math.ec.rfc7748.X25519
import org.kryptopass.core.protocol.DeviceIdDigest

fun ByteArray.bytes(): ByteString = ByteString.of(*this)

fun filled(size: Int, value: Int): ByteString = ByteArray(size) { value.toByte() }.bytes()

/** A device identity from fixed seeds, derived the way Desktop's `from_seed_material` does. */
class TestIdentity(staticSeed: Int, signingSeed: Int) : SyncIdentity {
    private val signing = Ed25519PrivateKeyParameters(ByteArray(32) { signingSeed.toByte() }, 0)

    override val publicIdentity: SyncPublicIdentity = run {
        val staticPublic = ByteArray(32)
        X25519.scalarMultBase(ByteArray(32) { staticSeed.toByte() }, 0, staticPublic, 0)
        val signingPublic = signing.generatePublicKey().encoded
        SyncPublicIdentity(
            deviceId = DeviceIdDigest.of(signingPublic).bytes(),
            signingPublicKey = signingPublic.bytes(),
            staticPublicKey = staticPublic.bytes(),
        )
    }

    override fun sign(message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, signing)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }
}

/** Trust in exactly [identities]. */
class TestTrust(vararg identities: SyncPublicIdentity) : TrustSource {
    private val known = identities.associateBy { it.deviceId }

    override fun lookup(deviceId: ByteString): SyncPublicIdentity? = known[deviceId]
}

/**
 * A keyring where a "signature" is a hash with the key's name: enough to tell who signed what, as nobody
 * here forges one but the tests that say so.
 */
class TestKeys(vararg keys: ByteString) : KeyTrust {
    val known = keys.toMutableSet()
    val accepted = keys.toMutableSet()
    val revoked = HashSet<ByteString>()

    override fun verify(key: ByteString, message: ByteArray, signature: ByteString): Boolean =
        key in known && signature == sign(key, message)

    override fun isRevoked(key: ByteString): Boolean = key in revoked

    override fun isAccepted(key: ByteString): Boolean = key in accepted

    companion object {
        fun sign(key: ByteString, message: ByteArray): ByteString = (key.toByteArray() + message).bytes().sha256()
    }
}

fun certificate(device: SyncIdentity, key: ByteString): Certificate {
    val identity = device.publicIdentity
    return Certificate(identity, key, 1, TestKeys.sign(key, Certificate.message(identity, key, 1)))
}

fun revocation(device: SyncIdentity, key: ByteString): Revocation {
    val id = device.publicIdentity.deviceId
    return Revocation(id, key, 2, TestKeys.sign(key, Revocation.message(id, key, 2)))
}

/** What [keys] say when they certified every one of [devices]. */
fun authorityFor(keys: List<ByteString>, vararg devices: SyncIdentity): Authority = Authority.of(
    Statements(certificates = devices.flatMap { device -> keys.map { certificate(device, it) } }),
    TestKeys(*keys.toTypedArray()),
)

/** Stores what the store's keyring verifies, as a session does. */
fun SyncStore.learn(keys: KeyTrust, certificates: List<Certificate>, revocations: List<Revocation> = emptyList()) =
    addStatements(Statements(certificates, revocations).verifiedNews(statements(), keys))

/** Hands [batch] to this store as a session with [peer] does. */
fun SyncStore.receive(batch: Batch, peer: SyncIdentity, keys: KeyTrust): ApplyOutcome {
    val authority = Authority.of(statements(), keys)
    verifyBatch(batch, authority)
    return apply(batch, peer.publicIdentity.deviceId, authority)
}

/** An in-memory [SyncStore] applying the same rules as the real ones. */
open class MemorySyncStore : SyncStore {
    protected val versions = TreeMap<ByteString, Version>(UNSIGNED_BYTES)
    protected val deletions = TreeMap<ByteString, Deletion>(UNSIGNED_BYTES)
    protected val blobs = TreeMap<ByteString, ByteString>(UNSIGNED_BYTES)
    private val shared = HashMap<ByteString, MutableSet<ByteString>>()
    private var known = Statements()
    private val waiting = LinkedHashMap<ByteString, SetAside>()

    val reasons: List<Reason> get() = waiting.values.map { it.reason }

    private val view = object : StoreView {
        override fun versionMeta(id: ByteString) = versions[id]?.let { it.recordId to it.hash() }
        override fun recipients(version: ByteString) = versions.getValue(version).recipients
        override fun heads(record: ByteString) = headsOf(record)
        override fun deletionHash(record: ByteString) = deletions[record]?.hash()
        override fun hasBlob(hash: ByteString) = hash in blobs
    }

    protected fun headsOf(record: ByteString): List<ByteString> {
        val mine = versions.values.filter { it.recordId == record }
        val parents = mine.flatMapTo(HashSet()) { version -> version.parents.map { it.versionId } }
        return mine.map { it.versionId }.filter { it !in parents }.sortedWith(UNSIGNED_BYTES)
    }

    override fun index(): StoreIndex = StoreIndex(
        versions.values.map { version ->
            VersionMeta(
                version.recordKind, version.recordId, version.versionId, version.author, version.hash(),
                version.parents.map { it.versionId }, version.recipients, version.blobs(),
            )
        },
        deletions.values.map { DeletionMeta(it.recordKind, it.recordId, it.author, it.hash(), it.recipients) },
    )

    override fun objectCount(): Int = versions.size + deletions.size

    override fun deletionCount(): Int = deletions.size

    override fun version(id: ByteString): Version? = versions[id]

    override fun deletion(record: ByteString): Deletion? = deletions[record]

    override fun blob(hash: ByteString): ByteString? = blobs[hash]

    override fun sharedRecords(peer: ByteString): Set<ByteString> = shared[peer].orEmpty()

    override fun statements(): Statements = known

    override fun addStatements(news: Statements) {
        known = Statements(known.certificates + news.certificates, known.revocations + news.revocations)
    }

    override fun isSetAside(hash: ByteString): Boolean = hash in waiting

    override fun apply(batch: Batch, peer: ByteString, authority: Authority): ApplyOutcome {
        val records = batch.deletions.map { it.recordId } + batch.versions.map { it.recordId }
        val plan = planApply(view, authority, batch, waiting.values.filter { it.record in records })
        plan.setAside.forEach { waiting[it.hash] = it }
        markShared(peer, plan.exchanged.toList())
        return carryOut(plan)
    }

    override fun reconsider(authority: Authority): ApplyOutcome {
        var total = ApplyOutcome(0, 0)
        for (record in waiting.values.map { it.record }.distinct()) {
            val plan = planApply(view, authority, Batch(), waiting.values.filter { it.record == record })
            val done = carryOut(plan)
            total = total.copy(
                inserted = total.inserted + done.inserted,
                deletions = total.deletions + done.deletions,
                removed = total.removed + done.removed,
            )
        }
        return total
    }

    private fun carryOut(plan: ApplyPlan): ApplyOutcome {
        val expected = objectCount() + plan.outcome.inserted
        plan.released.forEach(waiting::remove)
        for ((hash, reason) in plan.stillWaiting) {
            waiting[hash] = waiting.getValue(hash).let { SetAside(it.hash, it.batch, reason) }
        }
        plan.deletions.forEach {
            purge(it.recordId)
            deletions[it.recordId] = it
        }
        blobs.putAll(plan.blobs)
        plan.versions.forEach { versions[it.versionId] = it }
        if (plan.deletions.isNotEmpty()) collect()
        return plan.outcome.copy(removed = expected - objectCount())
    }

    fun revokeDevice(revocation: Revocation, identity: SyncIdentity, nowMillis: Long) {
        val again = endorse(this, revocation, identity, nowMillis)
        again.versions.forEach { versions[it.versionId] = it }
        again.deletions.forEach { deletions[it.recordId] = it }
        addStatements(Statements(revocations = listOf(revocation)))
    }

    override fun markShared(peer: ByteString, records: List<ByteString>) {
        shared.getOrPut(peer) { HashSet() }.addAll(records)
    }

    protected fun purge(record: ByteString) {
        versions.values.removeAll { it.recordId == record }
    }

    protected fun collect() {
        val used = versions.values.flatMapTo(HashSet()) { it.blobs() }
        blobs.keys.retainAll(used)
    }
}

/** Runs one round between [a] and [b], handing each message to the other side. */
fun runRound(a: SyncSession, b: SyncSession) {
    a.start(SyncSession.SYNC_VERSION, SyncSession.SYNC_VERSION)
    b.start(SyncSession.SYNC_VERSION, SyncSession.SYNC_VERSION)
    repeat(100_000) {
        val fromA = a.poll()
        if (fromA != null) b.onMessage(fromA.type, fromA.payload)
        val fromB = b.poll()
        if (fromB != null) a.onMessage(fromB.type, fromB.payload)
        if (fromA == null && fromB == null) return
    }
    error("the round did not settle")
}
