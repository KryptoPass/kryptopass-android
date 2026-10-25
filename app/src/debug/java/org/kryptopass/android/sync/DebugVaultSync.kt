package org.kryptopass.android.sync

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.pairing.DebugPairingIdentityStore
import org.kryptopass.android.pairing.DebugTrustRepository
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.SyncPublicIdentity
import java.io.File
import java.security.MessageDigest

/**
 * Sync of the user's vault with explicitly selected, already trusted Desktops.
 *
 * Unlike the synthetic exercise, the opt-in persists: a marker per peer records the local
 * identity, the peer and the OpenPGP fingerprint the user enabled. Every Desktop shares one
 * ledger whose vault ID both ends derive from that fingerprint, so no network message selects
 * the vault. A marker never grants trust; the peer is checked against pairing trust each time.
 */
class DebugVaultSync(private val context: Context, private val profile: ProfileId) : AutoCloseable {
    private var store: AndroidSyncLedgerStore? = null
    private var cachedBinding: DebugSyncLedgerBinding? = null
    private var cachedFingerprint: String? = null
    private var cachedRepository: SyncedVaultRepository? = null
    private var closed = false

    /** The fingerprint this peer was enabled with, or null when Sync with it is off. */
    @Synchronized
    fun enabledFingerprint(peer: DeviceId): String? = withIdentity(peer) { identity ->
        readMarker(identity, peer)
    }

    /** Opens the ledger for an enabled peer; null when the user has not enabled it. */
    @Synchronized
    fun existingBinding(peer: DeviceId): DebugSyncLedgerBinding? = withIdentity(peer) { identity ->
        val fingerprint = readMarker(identity, peer) ?: return@withIdentity null
        openBinding(identity, fingerprint, create = false)
    }

    /** Records the opt-in for [peer] and creates the shared ledger if this is the first one. */
    @Synchronized
    fun enable(peer: DeviceId, fingerprint: String): DebugSyncLedgerBinding = withIdentity(peer) { identity ->
        require(fingerprint.matches(FINGERPRINT)) { "vault_sync_fingerprint_invalid" }
        val marker = marker(peer, createDirectory = true)
        readMarker(identity, peer)?.let { existing ->
            check(existing == fingerprint) { "vault_sync_other_key_enabled" }
            return@withIdentity openBinding(identity, fingerprint, create = false)
        }
        val binding = openBinding(identity, fingerprint, create = true)
        val atomic = AtomicFile(marker)
        var pending: java.io.FileOutputStream? = null
        try {
            pending = atomic.startWrite()
            pending.write(markerBytes(identity, peer, fingerprint))
            atomic.finishWrite(pending)
            pending = null
            Os.chmod(marker.path, 0x180)
        } catch (failure: Exception) {
            pending?.let { atomic.failWrite(it) }
            throw failure
        }
        binding
    }

    /** Turns Sync with [peer] off. The ledger stays: other Desktops and the vault still use it. */
    @Synchronized
    fun disable(peer: DeviceId) {
        val marker = marker(peer, createDirectory = false)
        listOf(File(marker.path + ".new"), File(marker.path + ".bak"), marker)
            .filter(::regularExists)
            .forEach { check(it.delete()) { "vault_sync_marker_cleanup_failed" } }
    }

    /** Removes every opt-in after a profile reset; keeps the ledger as the vault's data. */
    @Synchronized
    fun disableAll() {
        val directory = markerDirectory(createDirectory = false)
        if (!directory.exists()) return
        checkNotNull(directory.listFiles()) { "vault_sync_marker_cleanup_failed" }
            .filter { it.name.matches(MARKER_FILE_NAME) }
            .forEach { check(it.delete()) { "vault_sync_marker_cleanup_failed" } }
    }

    /**
     * The adapter for a Desktop the user is enabling, before its opt-in is recorded. The caller
     * moves the local vault into the ledger first and only then calls [enable], so a failed
     * migration never leaves a marker that later binds a session to an incomplete ledger.
     */
    @Synchronized
    fun repositoryForEnabling(peer: DeviceId, fingerprint: String): SyncedVaultRepository = withIdentity(peer) { identity ->
        require(fingerprint.matches(FINGERPRINT)) { "vault_sync_fingerprint_invalid" }
        readMarker(identity, peer)?.let { existing -> check(existing == fingerprint) { "vault_sync_other_key_enabled" } }
        val binding = openBinding(identity, fingerprint, create = true)
        repositoryForBinding(identity, binding, fingerprint)
    }

    /**
     * Opens the existing local vault independently of which Desktops currently sync it.
     * Signing loads the pairing identity per revision, so the adapter holds no private key.
     */
    @Synchronized
    fun repository(fingerprint: String): SyncedVaultRepository? {
        check(!closed) { "vault_sync_closed" }
        require(fingerprint.matches(FINGERPRINT)) { "vault_sync_fingerprint_invalid" }
        if (!regularExists(ledgerFile())) return null
        val identity = loadIdentity() ?: return null
        identity.use {
            val binding = openBinding(identity, fingerprint, create = false)
            android.util.Log.i("KryptoPassVaultSync", "Local ledger opened independently of network sync selection")
            return repositoryForBinding(identity, binding, fingerprint)
        }
    }

    private fun repositoryForBinding(
        identity: LabIdentity,
        binding: DebugSyncLedgerBinding,
        fingerprint: String,
    ): SyncedVaultRepository {
        cachedRepository?.let { return it }
        val local = syncPublicIdentity(identity.publicIdentity())
        return SyncedVaultRepository(
            binding.ledger,
            ProfileSyncIdentity(context, profile, local),
            binding.trust,
            local.deviceId,
            vaultIdFor(fingerprint),
            fingerprint,
        ).also { cachedRepository = it }
    }

    /** The caller must drain sessions borrowing the binding before releasing this store. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cachedBinding = null
        cachedFingerprint = null
        cachedRepository = null
        store?.close()
        store = null
    }

    private fun openBinding(identity: LabIdentity, fingerprint: String, create: Boolean): DebugSyncLedgerBinding {
        cachedBinding?.let {
            check(cachedFingerprint == fingerprint) { "vault_sync_other_key_enabled" }
            return it
        }
        val vaultId = vaultIdFor(fingerprint)
        val local = syncPublicIdentity(identity.publicIdentity())
        val peers = DebugTrustRepository(context, profile, local.deviceId.toByteArray())
        peers.validateExistingProfile()
        val trust = PairingSyncTrustSource(local, peers)
        val path = ledgerFile()
        val database = if (create && !regularExists(path)) AndroidSyncLedgerStore.create(context, NAMESPACE, vaultId)
            else AndroidSyncLedgerStore.openExisting(context, NAMESPACE, vaultId)
        try {
            val binding = DebugSyncLedgerBinding(SyncLedger(database, trust), trust, fingerprint.decodeHex())
            store = database
            cachedBinding = binding
            cachedFingerprint = fingerprint
            return binding
        } catch (failure: Exception) { database.close(); throw failure }
    }

    private fun ledgerFile(): File =
        File(context.noBackupFilesDir, "kryptopass-sync-ledgers-v1/kryptopass-sync-ledger-v1-$NAMESPACE.db")

    private fun <T> withIdentity(peer: DeviceId, block: (LabIdentity) -> T): T {
        check(!closed) { "vault_sync_closed" }
        val identity = loadIdentity() ?: error("vault_sync_profile_unavailable")
        identity.use {
            val localId = identity.publicIdentity().deviceId()
            val peers = try { DebugTrustRepository(context, profile, localId) } finally { localId.fill(0) }
            peers.validateExistingProfile()
            check(peers.lookupTrustedPeer(peer.copyBytes()) != null) { "vault_sync_peer_not_trusted" }
            return block(identity)
        }
    }

    private fun loadIdentity(): LabIdentity? = when (val result = DebugPairingIdentityStore(context).loadExisting(profile)) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> null
    }

    private fun readMarker(identity: LabIdentity, peer: DeviceId): String? {
        val marker = marker(peer, createDirectory = false)
        check(!regularExists(File(marker.path + ".new")) && !regularExists(File(marker.path + ".bak"))) {
            "vault_sync_marker_incomplete"
        }
        if (!regularExists(marker)) return null
        check(marker.length() <= MAX_MARKER_BYTES) { "vault_sync_marker_invalid" }
        val lines = marker.readBytes().toString(Charsets.US_ASCII).split('\n')
        check(lines.size == 5 && lines[0] == MARKER_HEADER && lines[4].isEmpty()) { "vault_sync_marker_invalid" }
        check(lines[1] == identity.publicIdentity().deviceId().toByteString().hex()) { "vault_sync_marker_mismatch" }
        check(lines[2] == peer.copyBytes().toByteString().hex()) { "vault_sync_marker_mismatch" }
        check(lines[3].matches(FINGERPRINT)) { "vault_sync_marker_invalid" }
        return lines[3]
    }

    private fun enabledPeers(): List<DeviceId> {
        val directory = markerDirectory(createDirectory = false)
        if (!directory.exists()) return emptyList()
        return checkNotNull(directory.listFiles()) { "vault_sync_markers_unreadable" }
            .filter { it.name.matches(MARKER_NAME) }
            .mapNotNull { file -> runCatching { DeviceId(file.name.removeSuffix(".bind").decodeHex().toByteArray()) }.getOrNull() }
    }

    private fun marker(peer: DeviceId, createDirectory: Boolean): File =
        File(markerDirectory(createDirectory), peer.copyBytes().toByteString().hex() + ".bind")

    private fun markerDirectory(createDirectory: Boolean): File {
        val namespace = if (profile.value == DebugPairingIdentityStore.EMULATOR_PROFILE_NAME) {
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

    private fun markerBytes(identity: LabIdentity, peer: DeviceId, fingerprint: String): ByteArray =
        (MARKER_HEADER + "\n" +
            identity.publicIdentity().deviceId().toByteString().hex() + "\n" +
            peer.copyBytes().toByteString().hex() + "\n" +
            fingerprint + "\n").toByteArray(Charsets.US_ASCII)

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
        private const val NAMESPACE = "vault-v1"
        private const val MARKER_HEADER = "KryptoPass vault sync v1"
        private const val MAX_MARKER_BYTES = 256L
        private val FINGERPRINT = Regex("[0-9A-F]{40}")
        private val MARKER_NAME = Regex("[0-9a-f]{64}\\.bind")
        private val MARKER_FILE_NAME = Regex("[0-9a-f]{64}\\.bind(?:\\.(?:new|bak))?")
        private val VAULT_ID_DOMAIN = "org.kryptopass.vault-id.v1\u0000".toByteArray(Charsets.US_ASCII)

        /** Same derivation as Desktop: the first 16 bytes of SHA-256(domain || fingerprint bytes). */
        fun vaultIdFor(fingerprint: String): ByteString {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(VAULT_ID_DOMAIN)
            digest.update(fingerprint.decodeHex().toByteArray())
            return digest.digest().copyOf(16).toByteString()
        }
    }
}

/** Loads the pairing identity for each signature; nothing private outlives the call. */
private class ProfileSyncIdentity(
    private val context: Context,
    private val profile: ProfileId,
    override val publicIdentity: SyncPublicIdentity,
) : SyncIdentity {
    override fun sign(message: ByteArray): ByteArray {
        val identity = when (val result = DebugPairingIdentityStore(context).loadExisting(profile)) {
            is SecurityResult.Success -> result.value
            is SecurityResult.Failure -> throw SyncException(SyncError.INVALID_SIGNATURE)
        }
        return identity.use { PairingSyncIdentity(it).sign(message) }
    }

    override fun toString(): String = "ProfileSyncIdentity([redacted])"
}
