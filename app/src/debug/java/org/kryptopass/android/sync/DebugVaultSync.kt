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
 * The opt-in persists in one marker per peer, in one of three states:
 * - LEGACY (v1 marker): the vault ID is derived from the recorded OpenPGP fingerprint and the
 *   ledger is the single "vault-v1" file; the strict hello rules apply. Never rewritten.
 * - PENDING (v2 marker): the user enabled Sync but Desktop has not announced its vault ID yet.
 *   No ledger exists and the phone sends no SyncHello.
 * - ADOPTED (v2 marker): the opaque ID chosen by Desktop is persisted with the marker, and the
 *   ledger "vault-<id>" is created if missing. The ID does not depend on any key.
 * A marker never grants trust; the peer is checked against pairing trust each time.
 */
class DebugVaultSync(
    private val context: Context,
    private val profile: ProfileId,
    /** A fingerprint of a held key to announce in SyncHello; null when the phone holds none. */
    private val helloFingerprint: () -> String? = { null },
) : AutoCloseable {
    private class Opened(val store: AndroidSyncLedgerStore, val ledger: SyncLedger, val trust: PairingSyncTrustSource)

    /** What the persisted opt-in for one peer says. */
    enum class State { NONE, LEGACY, PENDING, ADOPTED }

    private sealed interface Marker {
        data class Legacy(val fingerprint: String) : Marker
        data object Pending : Marker
        data class Adopted(val vaultId: ByteString) : Marker
    }

    private val opened = HashMap<String, Opened>()
    private val repositories = HashMap<String, SyncedVaultRepository>()
    private var closed = false

    /** Persisted state of the opt-in for [peer]; adopted and pending never expose key material. */
    @Synchronized
    fun state(peer: DeviceId): State = withIdentity(peer) { identity ->
        when (readMarker(identity, peer)) {
            null -> State.NONE
            is Marker.Legacy -> State.LEGACY
            Marker.Pending -> State.PENDING
            is Marker.Adopted -> State.ADOPTED
        }
    }

    /**
     * Records the opt-in for a Desktop that has no legacy binding: it waits for Desktop's vault
     * ID. A legacy or already adopted peer keeps its state and returns its binding.
     */
    @Synchronized
    fun activate(peer: DeviceId): DebugSyncLedgerBinding? = withIdentity(peer) { identity ->
        when (val marker = readMarker(identity, peer)) {
            is Marker.Legacy -> openLegacy(identity, marker.fingerprint, create = false)
            is Marker.Adopted -> openAdopted(identity, marker.vaultId)
            Marker.Pending -> null
            null -> {
                writeMarker(marker(peer, createDirectory = true), markerBytes(identity, peer, "pending", "-"))
                null
            }
        }
    }

    /**
     * Moves an enabled peer back to PENDING after the user accepted a new vault link from Desktop.
     * The old ledger file is not touched; only the marker changes, atomically.
     */
    @Synchronized
    fun resetToPending(peer: DeviceId) = withIdentity(peer) { identity ->
        checkNotNull(readMarker(identity, peer)) { "vault_sync_not_enabled" }
        writeMarker(marker(peer, createDirectory = true), markerBytes(identity, peer, "pending", "-"))
    }

    /**
     * Adopts [vaultId], announced by the authenticated Desktop, while [peer] is PENDING. The ID is
     * persisted first and the ledger created or opened afterwards, so a crash in between is
     * repaired by the next open. Anything but PENDING is refused: an adopted ID never changes.
     */
    @Synchronized
    fun adopt(peer: DeviceId, vaultId: ByteString): DebugSyncLedgerBinding = withIdentity(peer) { identity ->
        check(vaultId.size == 16 && vaultId.toByteArray().any { it != 0.toByte() }) { "vault_sync_vault_id_invalid" }
        check(readMarker(identity, peer) == Marker.Pending) { "vault_sync_not_pending" }
        writeMarker(marker(peer, createDirectory = true), markerBytes(identity, peer, "adopted", vaultId.hex()))
        openAdopted(identity, vaultId)
    }

    /** The fingerprint a LEGACY peer was enabled with; null for every other state. */
    @Synchronized
    fun enabledFingerprint(peer: DeviceId): String? = withIdentity(peer) { identity ->
        (readMarker(identity, peer) as? Marker.Legacy)?.fingerprint
    }

    /**
     * Opens the ledger for an enabled peer; null when the user has not enabled it, while the
     * adoption is pending, or when an adopted binding has no held key to announce.
     */
    @Synchronized
    fun existingBinding(peer: DeviceId): DebugSyncLedgerBinding? = withIdentity(peer) { identity ->
        when (val marker = readMarker(identity, peer)) {
            null, Marker.Pending -> null
            is Marker.Legacy -> openLegacy(identity, marker.fingerprint, create = false)
            is Marker.Adopted -> openAdopted(identity, marker.vaultId)
        }
    }

    /** Records the opt-in for [peer] and creates the shared ledger if this is the first one. */
    @Synchronized
    fun enable(peer: DeviceId, fingerprint: String): DebugSyncLedgerBinding = withIdentity(peer) { identity ->
        require(fingerprint.matches(FINGERPRINT)) { "vault_sync_fingerprint_invalid" }
        val marker = marker(peer, createDirectory = true)
        when (val existing = readMarker(identity, peer)) {
            is Marker.Legacy -> {
                check(existing.fingerprint == fingerprint) { "vault_sync_other_key_enabled" }
                return@withIdentity openLegacy(identity, fingerprint, create = false)
            }
            null -> Unit
            else -> error("vault_sync_not_legacy")
        }
        val binding = openLegacy(identity, fingerprint, create = true)
        writeMarker(marker, markerBytes(identity, peer, fingerprint))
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
        (readMarker(identity, peer) as? Marker.Legacy)?.let { existing ->
            check(existing.fingerprint == fingerprint) { "vault_sync_other_key_enabled" }
        }
        val binding = openLegacy(identity, fingerprint, create = true)
        repositoryForBinding(identity, binding, LEGACY_NAMESPACE, vaultIdFor(fingerprint), fingerprint, legacy = true)
    }

    /**
     * Opens the existing local vault independently of which Desktops currently sync it. A legacy
     * ledger stays selected while a legacy opt-in exists; otherwise the most recently adopted
     * ledger is, and older files are left on disk untouched. Signing loads the pairing identity
     * per revision, so the adapter holds no private key.
     */
    @Synchronized
    fun repository(fingerprint: String): SyncedVaultRepository? {
        check(!closed) { "vault_sync_closed" }
        require(fingerprint.matches(FINGERPRINT)) { "vault_sync_fingerprint_invalid" }
        val identity = loadIdentity() ?: return null
        identity.use {
            val adopted = adoptedIds(identity)
            val legacyExists = regularExists(ledgerFile(LEGACY_NAMESPACE))
            val legacyOptIn = legacyExists && hasLegacyMarker(identity)
            val chosenAdopted = if (legacyOptIn) null else adopted.firstOrNull { regularExists(ledgerFile(namespaceFor(it))) }
            if (chosenAdopted != null) {
                val announce = helloFingerprint() ?: fingerprint
                val binding = openAdopted(identity, chosenAdopted, announce)
                return repositoryForBinding(identity, binding, namespaceFor(chosenAdopted), chosenAdopted, announce, legacy = false)
            }
            if (!legacyExists) return null
            val binding = openLegacy(identity, fingerprint, create = false)
            android.util.Log.i("KryptoPassVaultSync", "Local ledger opened independently of network sync selection")
            return repositoryForBinding(identity, binding, LEGACY_NAMESPACE, vaultIdFor(fingerprint), fingerprint, legacy = true)
        }
    }

    private fun repositoryForBinding(
        identity: LabIdentity,
        binding: DebugSyncLedgerBinding,
        namespace: String,
        vaultId: ByteString,
        fingerprint: String,
        legacy: Boolean,
    ): SyncedVaultRepository {
        repositories[namespace]?.let { return it }
        val local = syncPublicIdentity(identity.publicIdentity())
        return SyncedVaultRepository(
            binding.ledger,
            ProfileSyncIdentity(context, profile, local),
            binding.trust,
            local.deviceId,
            vaultId,
            fingerprint,
            legacyBinding = legacy,
        ).also { repositories[namespace] = it }
    }

    /** The caller must drain sessions borrowing the binding before releasing this store. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        repositories.clear()
        opened.values.forEach { runCatching { it.store.close() } }
        opened.clear()
    }

    private fun openLegacy(identity: LabIdentity, fingerprint: String, create: Boolean): DebugSyncLedgerBinding {
        opened[LEGACY_NAMESPACE]?.let { _ ->
            check(legacyFingerprint == fingerprint) { "vault_sync_other_key_enabled" }
        }
        val ledger = openLedger(identity, LEGACY_NAMESPACE, vaultIdFor(fingerprint), create)
        legacyFingerprint = fingerprint
        return DebugSyncLedgerBinding(ledger.ledger, ledger.trust, fingerprint.decodeHex(), strictPeerFingerprint = true, realVault = true)
    }

    private fun openAdopted(identity: LabIdentity, vaultId: ByteString, announce: String? = helloFingerprint()): DebugSyncLedgerBinding {
        val ledger = openLedger(identity, namespaceFor(vaultId), vaultId, create = true)
        val fingerprint = announce ?: error("vault_sync_no_key")
        return DebugSyncLedgerBinding(ledger.ledger, ledger.trust, fingerprint.decodeHex(), strictPeerFingerprint = false, realVault = true)
    }

    private fun openLedger(identity: LabIdentity, namespace: String, vaultId: ByteString, create: Boolean): Opened {
        opened[namespace]?.let { return it }
        val local = syncPublicIdentity(identity.publicIdentity())
        val peers = DebugTrustRepository(context, profile, local.deviceId.toByteArray())
        peers.validateExistingProfile()
        val trust = PairingSyncTrustSource(local, peers)
        val path = ledgerFile(namespace)
        val database = if (create && !regularExists(path)) AndroidSyncLedgerStore.create(context, namespace, vaultId)
            else AndroidSyncLedgerStore.openExisting(context, namespace, vaultId)
        try {
            return Opened(database, SyncLedger(database, trust), trust).also { opened[namespace] = it }
        } catch (failure: Exception) { database.close(); throw failure }
    }

    private var legacyFingerprint: String? = null

    private fun ledgerFile(namespace: String): File =
        File(context.noBackupFilesDir, "kryptopass-sync-ledgers-v1/kryptopass-sync-ledger-v1-$namespace.db")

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

    private fun readMarker(identity: LabIdentity, peer: DeviceId): Marker? {
        val marker = marker(peer, createDirectory = false)
        check(!regularExists(File(marker.path + ".new")) && !regularExists(File(marker.path + ".bak"))) {
            "vault_sync_marker_incomplete"
        }
        if (!regularExists(marker)) return null
        check(marker.length() <= MAX_MARKER_BYTES) { "vault_sync_marker_invalid" }
        val lines = marker.readBytes().toString(Charsets.US_ASCII).split('\n')
        check(lines.size >= 5 && lines.last().isEmpty()) { "vault_sync_marker_invalid" }
        check(lines[1] == identity.publicIdentity().deviceId().toByteString().hex()) { "vault_sync_marker_mismatch" }
        check(lines[2] == peer.copyBytes().toByteString().hex()) { "vault_sync_marker_mismatch" }
        return when (lines[0]) {
            MARKER_HEADER -> {
                check(lines.size == 5 && lines[3].matches(FINGERPRINT)) { "vault_sync_marker_invalid" }
                Marker.Legacy(lines[3])
            }
            MARKER_HEADER_V2 -> {
                check(lines.size == 6) { "vault_sync_marker_invalid" }
                when (lines[3]) {
                    "pending" -> { check(lines[4] == "-") { "vault_sync_marker_invalid" }; Marker.Pending }
                    "adopted" -> {
                        check(lines[4].matches(VAULT_ID_HEX)) { "vault_sync_marker_invalid" }
                        val id = lines[4].decodeHex()
                        check(id.toByteArray().any { it != 0.toByte() }) { "vault_sync_marker_invalid" }
                        Marker.Adopted(id)
                    }
                    else -> error("vault_sync_marker_invalid")
                }
            }
            else -> error("vault_sync_marker_invalid")
        }
    }

    /** Adopted vault IDs of every peer, most recently written first. */
    private fun adoptedIds(identity: LabIdentity): List<ByteString> =
        enabledPeers().mapNotNull { peer ->
            val marker = runCatching { readMarker(identity, peer) }.getOrNull() as? Marker.Adopted ?: return@mapNotNull null
            marker.vaultId to marker(peer, createDirectory = false).lastModified()
        }.sortedByDescending { it.second }.map { it.first }.distinct()

    private fun hasLegacyMarker(identity: LabIdentity): Boolean =
        enabledPeers().any { peer -> runCatching { readMarker(identity, peer) }.getOrNull() is Marker.Legacy }

    private fun writeMarker(marker: File, bytes: ByteArray) {
        val atomic = AtomicFile(marker)
        var pending: java.io.FileOutputStream? = null
        try {
            pending = atomic.startWrite()
            pending.write(bytes)
            atomic.finishWrite(pending)
            pending = null
            Os.chmod(marker.path, 0x180)
        } catch (failure: Exception) {
            pending?.let { atomic.failWrite(it) }
            throw failure
        }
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

    private fun markerBytes(identity: LabIdentity, peer: DeviceId, state: String, vaultIdHex: String): ByteArray =
        (MARKER_HEADER_V2 + "\n" +
            identity.publicIdentity().deviceId().toByteString().hex() + "\n" +
            peer.copyBytes().toByteString().hex() + "\n" +
            state + "\n" + vaultIdHex + "\n").toByteArray(Charsets.US_ASCII)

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
        private const val LEGACY_NAMESPACE = "vault-v1"
        private const val MARKER_HEADER = "KryptoPass vault sync v1"
        private const val MARKER_HEADER_V2 = "KryptoPass vault sync v2"
        private val VAULT_ID_HEX = Regex("[0-9a-f]{32}")

        private fun namespaceFor(vaultId: ByteString) = "vault-" + vaultId.hex()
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
