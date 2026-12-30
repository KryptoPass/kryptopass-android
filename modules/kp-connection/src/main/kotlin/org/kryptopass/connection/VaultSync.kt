package org.kryptopass.connection

import android.content.Context
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.devices.DeviceId
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.then
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.Identities
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.TrustStore
import org.kryptopass.store.AndroidVaultStore
import org.kryptopass.sync.Certificate
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncPublicIdentity

/**
 * This device's vault and which paired devices sync with it.
 *
 * The vault belongs to this device and needs no other: opening it creates the device identity when
 * there is none, as Desktop does. An existing or damaged identity is never replaced. Which keys go
 * to each peer is one marker per peer; a marker never grants trust, which is checked on every use.
 */
internal class VaultSync(
    private val context: Context,
    private val identities: Identities,
    /** The keys this phone holds, which it syncs with every peer it enabled. */
    private val keys: HeldKeys,
    private val trust: TrustStore,
    open: (Context) -> AndroidVaultStore,
) : AutoCloseable {
    private val keyTrust = HeldKeyTrust(keys)
    private val markers = SyncMarkers(context)
    /** What it runs under its lock never takes the lock of this object. */
    private val loans = VaultLoans({ open(context) }, { android.util.Log.i("KryptoPassSync", it) })
    @Volatile private var closed = false

    fun enabled(peer: DeviceId): Boolean = markers.has(peer)

    /** Null if the peer does not sync or there is no key. What it gives has to be closed. */
    fun borrow(peer: DeviceId, renew: () -> Unit): VaultTurn? {
        if (!enabled(peer)) return null
        val keys = held().map { it.decodeHex() }
        if (keys.isEmpty()) return null
        return withIdentity(peer) { identity ->
            val local = syncPublicIdentity(identity.publicIdentity())
            val peers = trust.of(local.deviceId.toByteArray())
            check(peers.lookupTrustedPeer(peer.copyBytes()) != null) { "vault_sync_peer_not_trusted" }
            loans.borrow(renew, { enabled(peer) }) { vault -> SyncBinding(vault, DeviceSyncTrust(local, peers), keyTrust, keys) }
        }
    }

    /** Runs [work] while nothing here uses the vault or can open it. Sync ends up off with every device. */
    suspend fun <T : Any> without(work: suspend () -> T): T? = loans.letGo(markers::removeAll, work)

    /** Records that [peer] syncs. Other devices keep their state. */
    fun enable(peer: DeviceId) = loans.unlessLetGo {
        withIdentity(peer) { markers.put(peer) }
        // It may have been forgotten, and its marker cleaned, just before this one was written: linked again, it would start on.
        try {
            withIdentity(peer) {}
        } catch (failure: Exception) {
            markers.remove(peer)
            throw failure
        }
    }

    /** Stops syncing with [peer]. The vault stays: it belongs to this device. */
    fun disable(peer: DeviceId) = markers.remove(peer)

    /** Removes every opt-in after a profile reset; keeps the vault. */
    fun disableAll() = markers.removeAll()

    /** This device's vault, creating the device identity if it is new. Null if the identity cannot be read or the vault is let go. */
    @Synchronized
    fun vault(): OpenVault? {
        check(!closed) { "vault_sync_closed" }
        val identity = ensureIdentity() ?: return null
        return identity.use {
            loans.shared()?.let { store ->
                OpenVault(store, OwnSyncIdentity(identities, syncPublicIdentity(identity.publicIdentity())), keyTrust)
            }
        }
    }

    /** What the held keys say about this device and [peer]. */
    fun standing(peer: DeviceId): SyncStanding {
        val local = localIdentity().deviceId
        val held = held()
        return loans.lend { store ->
            val known = store.statements()
            SyncStanding(
                uncertified = held - known.certifying(local).toSet() - known.revoking(local).toSet(),
                revoked = held.filter { it in known.revoking(local) },
                peerKeys = known.certifying(peer.copyBytes().toByteString()).filter { it in held },
                setAside = store.setAsideFrom(peer.copyBytes().toByteString()),
            )
        }
    }

    /**
     * Certifies this device with a held key. Does nothing if the key certified it before. Nothing is locked while the
     * person is asked for the key.
     */
    suspend fun certify(fingerprint: String): KeyAnswer<Unit> {
        val device = localIdentity()
        val known = try { loans.lend { it.statements() } } catch (failure: VaultAwayException) { return KeyAnswer.Failed(failure) }
        if (fingerprint in known.revoking(device.deviceId)) return KeyAnswer.Failed(DeviceRevokedException())
        if (fingerprint in known.certifying(device.deviceId)) return KeyAnswer.Done(Unit)
        val key = fingerprint.decodeHex()
        val now = System.currentTimeMillis()
        return keys.sign(fingerprint, Certificate.message(device, key, now)).then { signature ->
            written { it.addStatements(Statements(certificates = listOf(Certificate(device, key, now, signature.toByteString())))) }
                .also { if (it is KeyAnswer.Done) android.util.Log.i("KryptoPassSync", "This device was certified for a key") }
        }
    }

    /** The held keys that certify [device]. */
    fun certifying(device: ByteString): List<String> {
        val held = held()
        return loans.lend { it.statements() }.certifying(device).filter { it in held }
    }

    /**
     * Takes back, for good, what a held key certified about [device]. What this vault already has from it
     * stays, signed again by this device.
     */
    suspend fun revoke(device: ByteString, fingerprint: String): KeyAnswer<Unit> {
        val key = fingerprint.decodeHex()
        val now = System.currentTimeMillis()
        return keys.sign(fingerprint, Revocation.message(device, key, now)).then { signature ->
            val identity = OwnSyncIdentity(identities, localIdentity())
            written { it.revokeDevice(Revocation(device, key, now, signature.toByteString()), identity, now) }
                .also { if (it is KeyAnswer.Done) android.util.Log.i("KryptoPassSync", "The certificate of a device was revoked") }
        }
    }

    /** The key is asked for without the vault, which is borrowed only to write. */
    private fun written(write: (AndroidVaultStore) -> Unit): KeyAnswer<Unit> = try {
        loans.lend(write)
        KeyAnswer.Done(Unit)
    } catch (failure: VaultAwayException) {
        KeyAnswer.Failed(failure)
    }

    private fun held(): List<String> = keys.certificates()?.keys?.toList() ?: throw SyncException(SyncError.STORAGE)

    @Synchronized
    private fun localIdentity(): SyncPublicIdentity {
        check(!closed) { "vault_sync_closed" }
        val identity = readIdentity()
        return identity.use { syncPublicIdentity(it.publicIdentity()) }
    }

    /** The caller must drain sessions borrowing the store before releasing it. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { loans.close() }
    }

    /** For what opens the vault to write: the only thing here that may create it. */
    private fun ensureIdentity(): DeviceIdentity? =
        (identities.readOrCreate() as? OwnIdentity.Ready)?.identity?.also {
            // Every time: a cut between the identity and its list is mended here.
            val own = it.publicIdentity().deviceId()
            try { trust.open(own) } finally { own.fill(0) }
        }

    private fun readIdentity(): DeviceIdentity =
        (identities.read() as? OwnIdentity.Ready)?.identity ?: error("vault_sync_profile_unavailable")

    private fun <T> withIdentity(peer: DeviceId, block: (DeviceIdentity) -> T): T {
        check(!closed) { "vault_sync_closed" }
        val identity = readIdentity()
        identity.use {
            val localId = identity.publicIdentity().deviceId()
            val peers = try { trust.of(localId) } finally { localId.fill(0) }
            check(peers.lookupTrustedPeer(peer.copyBytes()) != null) { "vault_sync_peer_not_trusted" }
            return block(identity)
        }
    }
}

/**
 * The one vault of this device, the identity that signs what is written in it, and who may write with each key. Whoever
 * gets it does not close it.
 */
class OpenVault(val store: AndroidVaultStore, val identity: SyncIdentity, val trust: KeyTrust)

/** The key took back this device's certificate: only a new device identity can be certified again. */
internal class DeviceRevokedException : Exception("device_revoked")

/** How this device and a peer stand with the held keys. */
internal class SyncStanding(
    /** Held keys that do not certify this device yet. */
    val uncertified: List<String>,
    /** Held keys that took back this device's certificate. */
    val revoked: List<String>,
    /** Held keys that certify the peer. */
    val peerKeys: List<String>,
    /** Changes the peer brought that were not applied, for lack of proof or permission. */
    val setAside: Int,
)

private fun Statements.revoking(device: ByteString): List<String> =
    revocations.filter { it.device == device }.map { it.key.fingerprint() }

private fun Statements.certifying(device: ByteString): List<String> =
    certificates.filter { it.device.deviceId == device }.map { it.key.fingerprint() } - revoking(device).toSet()

/** Loads the pairing identity for each signature; nothing private outlives the call. */
private class OwnSyncIdentity(
    private val identities: Identities,
    override val publicIdentity: SyncPublicIdentity,
) : SyncIdentity {
    override fun sign(message: ByteArray): ByteArray {
        val identity = (identities.read() as? OwnIdentity.Ready)?.identity ?: throw SyncException(SyncError.INVALID_SIGNATURE)
        return identity.use { DeviceSyncIdentity(it).sign(message) }
    }

    override fun toString(): String = "OwnSyncIdentity([redacted])"
}
