package org.kryptopass.android.sync

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.pairing.PairingIdentityStore
import org.kryptopass.android.pairing.ProfileState
import org.kryptopass.android.pairing.TrustRepository
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.VaultRepository
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.sync.Certificate
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncPublicIdentity
import org.kryptopass.vaultstore.AndroidVaultStore
import java.io.File

/**
 * This device's vault and which paired devices sync with it.
 *
 * The vault belongs to this device and needs no other: opening it creates the device identity when
 * there is none, as Desktop does. An existing or damaged identity is never replaced. Which keys go
 * to each peer is one marker per peer; a marker never grants trust, which is checked on every use.
 */
class VaultSync(
    private val context: Context,
    private val profile: ProfileId,
    /**
     * Fingerprint and public certificate of the keys this phone holds, which it syncs with every peer it
     * enabled; null when they cannot be read.
     */
    private val heldKeys: () -> Map<String, ByteArray>?,
) : AutoCloseable, DeviceAuthority {
    private val keyTrust = KeyringTrust(heldKeys)
    private var store: AndroidVaultStore? = null
    private var repository: VaultRepository? = null
    private var closed = false

    @Synchronized
    fun enabled(peer: DeviceId): Boolean = regularExists(marker(peer, createDirectory = false))

    /** The store and keys for a peer that syncs; null when it does not or no key is held. */
    @Synchronized
    fun binding(peer: DeviceId): SyncBinding? {
        if (!enabled(peer)) return null
        val keys = held().map { it.decodeHex() }
        if (keys.isEmpty()) return null
        return withIdentity(peer) { identity ->
            val local = syncPublicIdentity(identity.publicIdentity())
            val peers = TrustRepository(context, profile, local.deviceId.toByteArray())
            peers.validateExistingProfile()
            SyncBinding(openStore(), PairingSyncTrustSource(local, peers), keyTrust, keys)
        }
    }

    /** Records that [peer] syncs. Other devices keep their state. */
    @Synchronized
    fun enable(peer: DeviceId) = withIdentity(peer) {
        val file = marker(peer, createDirectory = true)
        val atomic = AtomicFile(file)
        var pending: java.io.FileOutputStream? = null
        try {
            pending = atomic.startWrite()
            pending.write(MARKER_BYTES)
            atomic.finishWrite(pending)
            pending = null
            Os.chmod(file.path, 0x180)
        } catch (failure: Exception) {
            pending?.let { atomic.failWrite(it) }
            throw failure
        }
    }

    /** Stops syncing with [peer]. The vault stays: it belongs to this device. */
    @Synchronized
    fun disable(peer: DeviceId) {
        val marker = marker(peer, createDirectory = false)
        listOf(File(marker.path + ".new"), File(marker.path + ".bak"), marker)
            .filter(::regularExists)
            .forEach { check(it.delete()) { "vault_sync_marker_cleanup_failed" } }
    }

    /** Removes every opt-in after a profile reset; keeps the vault. */
    @Synchronized
    fun disableAll() {
        val directory = markerDirectory(createDirectory = false)
        if (!directory.exists()) return
        checkNotNull(directory.listFiles()) { "vault_sync_marker_cleanup_failed" }
            .filter { it.name.matches(MARKER_FILE_NAME) }
            .forEach { check(it.delete()) { "vault_sync_marker_cleanup_failed" } }
    }

    /** This device's vault, creating it and the device identity if they are new. */
    @Synchronized
    fun repository(): VaultRepository? {
        check(!closed) { "vault_sync_closed" }
        repository?.let { return it }
        val identity = ensureIdentity() ?: return null
        identity.use {
            val local = syncPublicIdentity(identity.publicIdentity())
            return VaultRepository(openStore(), ProfileSyncIdentity(context, profile, local)).also { repository = it }
        }
    }

    /** What the held keys say about this device and [peer]. */
    @Synchronized
    fun standing(peer: DeviceId): SyncStanding {
        val known = openStore().statements()
        val local = localIdentity().deviceId
        val held = held()
        return SyncStanding(
            uncertified = held - known.certifying(local).toSet() - known.revoking(local).toSet(),
            revoked = held.filter { it in known.revoking(local) },
            peerKeys = known.certifying(peer.copyBytes().toByteString()).filter { it in held },
            setAside = openStore().setAsideFrom(peer.copyBytes().toByteString()),
        )
    }

    @Synchronized
    override fun certify(fingerprint: String, sign: StatementSigner) {
        val device = localIdentity()
        val known = openStore().statements()
        if (fingerprint in known.revoking(device.deviceId)) throw DeviceRevokedException()
        if (fingerprint in known.certifying(device.deviceId)) return
        val key = fingerprint.decodeHex()
        val now = System.currentTimeMillis()
        val signature = sign(Certificate.message(device, key, now)).toByteString()
        openStore().addStatements(Statements(certificates = listOf(Certificate(device, key, now, signature))))
        android.util.Log.i("KryptoPassSync", "This device was certified for a key")
    }

    @Synchronized
    override fun certifying(device: ByteString): List<String> {
        val held = held()
        return openStore().statements().certifying(device).filter { it in held }
    }

    @Synchronized
    override fun revoke(device: ByteString, fingerprint: String, sign: StatementSigner) {
        val key = fingerprint.decodeHex()
        val now = System.currentTimeMillis()
        val signature = sign(Revocation.message(device, key, now)).toByteString()
        openStore().revokeDevice(
            Revocation(device, key, now, signature), ProfileSyncIdentity(context, profile, localIdentity()), now,
        )
        android.util.Log.i("KryptoPassSync", "The certificate of a device was revoked")
    }

    private fun held(): List<String> = heldKeys()?.keys?.toList() ?: throw SyncException(SyncError.STORAGE)

    private fun localIdentity(): SyncPublicIdentity {
        check(!closed) { "vault_sync_closed" }
        val identity = ensureIdentity() ?: error("vault_sync_profile_unavailable")
        return identity.use { syncPublicIdentity(it.publicIdentity()) }
    }

    /** The caller must drain sessions borrowing the store before releasing it. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        repository = null
        store?.let { runCatching { it.close() } }
        store = null
    }

    private fun openStore(): AndroidVaultStore =
        store ?: AndroidVaultStore.open(context).also { store = it }

    private fun ensureIdentity(): DeviceIdentity? {
        val identities = PairingIdentityStore(context)
        val state = (identities.profileState(profile) as? SecurityResult.Success)?.value ?: return null
        if (state == ProfileState.ABSENT) {
            TrustRepository.validateNewProfileCreation(context, profile)
            val created = DeviceIdentity.generate()
            try {
                if (identities.createNew(profile, created) !is SecurityResult.Success) return null
                TrustRepository(context, profile, created.publicIdentity().deviceId()).prepare()
                android.util.Log.i("KryptoPassVault", "Device identity created for this vault")
            } finally {
                created.close()
            }
        }
        return (identities.loadExisting(profile) as? SecurityResult.Success)?.value
    }

    private fun <T> withIdentity(peer: DeviceId, block: (DeviceIdentity) -> T): T {
        check(!closed) { "vault_sync_closed" }
        val identity = (PairingIdentityStore(context).loadExisting(profile) as? SecurityResult.Success)?.value
            ?: error("vault_sync_profile_unavailable")
        identity.use {
            val localId = identity.publicIdentity().deviceId()
            val peers = try { TrustRepository(context, profile, localId) } finally { localId.fill(0) }
            peers.validateExistingProfile()
            check(peers.lookupTrustedPeer(peer.copyBytes()) != null) { "vault_sync_peer_not_trusted" }
            return block(identity)
        }
    }

    private fun marker(peer: DeviceId, createDirectory: Boolean): File =
        File(markerDirectory(createDirectory), peer.copyBytes().toByteString().hex() + ".bind")

    private fun markerDirectory(createDirectory: Boolean): File {
        val namespace = if (profile.value == PairingIdentityStore.DEVICE_PROFILE_NAME) {
            "kryptopass-vault-sync-v1"
        } else {
            "kryptopass-vault-sync-v1-${profile.value}"
        }
        val directory = File(context.noBackupFilesDir, namespace)
        val stat = try { Os.lstat(directory.path) } catch (failure: ErrnoException) {
            if (failure.errno != OsConstants.ENOENT) throw failure
            null
        }
        if (stat == null && createDirectory) {
            check(directory.mkdir())
            Os.chmod(directory.path, 0x1c0)
        }
        if (stat != null) {
            check(stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFDIR &&
                stat.st_uid == android.os.Process.myUid() && stat.st_mode and 0x3f == 0)
        }
        return directory
    }

    private fun regularExists(file: File): Boolean {
        val stat = try { Os.lstat(file.path) } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return false
            throw error
        }
        check(stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFREG &&
            stat.st_uid == android.os.Process.myUid() && stat.st_mode and 0x3f == 0)
        return true
    }

    companion object {
        private val MARKER_BYTES = "KryptoPass vault sync v1\n".toByteArray(Charsets.US_ASCII)
        private val MARKER_FILE_NAME = Regex("[0-9a-f]{64}\\.bind(?:\\.(?:new|bak))?")
    }
}

/** How this device and a peer stand with the held keys. */
class SyncStanding(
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
private class ProfileSyncIdentity(
    private val context: Context,
    private val profile: ProfileId,
    override val publicIdentity: SyncPublicIdentity,
) : SyncIdentity {
    override fun sign(message: ByteArray): ByteArray {
        val identity = when (val result = PairingIdentityStore(context).loadExisting(profile)) {
            is SecurityResult.Success -> result.value
            is SecurityResult.Failure -> throw SyncException(SyncError.INVALID_SIGNATURE)
        }
        return identity.use { PairingSyncIdentity(it).sign(message) }
    }

    override fun toString(): String = "ProfileSyncIdentity([redacted])"
}
