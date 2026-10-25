package org.kryptopass.android.sync

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.pairing.DebugPairingIdentityStore
import org.kryptopass.android.pairing.DebugTrustRepository
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.android.ui.SyntheticSyncSnapshot
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.sync.SyncLedger
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** Public fixture only. Does not import into, unlock, or modify the user's vault/Keystore. */
class DebugSyntheticSyncVault(private val context: Context, private val profile: ProfileId) : AutoCloseable {
    private val engine = OpenPgpEngine()
    private var store: AndroidSyncLedgerStore? = null
    private var cachedBinding: DebugSyncLedgerBinding? = null
    private var closed = false
    private var optInsStopped = false

    @Synchronized
    fun revoke(peer: DeviceId) {
        val marker = marker(peer, createDirectory = false)
        deleteMarkers(listOf(File(marker.path + ".new"), File(marker.path + ".bak"), marker))
    }

    /** Drain borrowed sessions before resetting the profile-bound ledger handle. */
    @Synchronized
    fun resetOptIns() {
        clearMarkers()
        cachedBinding = null
        store?.close()
        store = null
    }

    /** Reject late queued actions while sessions finish borrowing the ledger. */
    @Synchronized
    fun stopOptIns() {
        optInsStopped = true
        clearMarkers()
    }

    @Synchronized
    fun existingBinding(peer: DeviceId): DebugSyncLedgerBinding? = withIdentity(peer) { identity ->
        val marker = marker(peer, createDirectory = false)
        checkNoPendingMarker(marker)
        if (!regularExists(marker)) return@withIdentity null
        if (marker.length() > 200L || !marker.readBytes().contentEquals(markerBytes(identity, peer))) {
            error("synthetic_sync_binding_mismatch")
        }
        openBinding(identity, create = false)
    }

    @Synchronized
    fun enable(peer: DeviceId): DebugSyncLedgerBinding = withIdentity(peer) { identity ->
        val marker = marker(peer, createDirectory = true)
        checkNoPendingMarker(marker)
        if (regularExists(marker)) return@withIdentity existingBinding(peer) ?: error("synthetic_sync_binding_missing")
        val binding = openBinding(identity, create = true)
        val atomic = AtomicFile(marker)
        var pending: java.io.FileOutputStream? = null
        try {
            pending = atomic.startWrite()
            pending.write(markerBytes(identity, peer))
            atomic.finishWrite(pending)
            pending = null
            Os.chmod(marker.path, 0x180)
        } catch (failure: Exception) {
            pending?.let { atomic.failWrite(it) }
            throw failure
        }
        binding
    }

    @Synchronized
    fun snapshot(peer: DeviceId, phase: String, automaticRounds: Boolean = false): SyntheticSyncSnapshot {
        val binding = existingBinding(peer) ?: return SyntheticSyncSnapshot(false)
        return withRepository(peer, binding) { repository, key, _ ->
            SyntheticSyncSnapshot(true, binding.ledger.revisionCount(), phase, repository.listEntries(listOf(key)).entries, automaticRounds)
        }
    }

    @Synchronized
    fun mutate(peer: DeviceId, action: String, recordId: String?) {
        val binding = existingBinding(peer) ?: error("synthetic_sync_not_enabled")
        withRepository(peer, binding) { repository, key, certificate ->
            if (action == "create") {
                repository.save(LocalVaultEntry(
                    id = UUID.randomUUID().toString(), revision = 0, title = "Prueba Android",
                    kind = LocalEntryKind.LOGIN, username = "synthetic@example.invalid",
                    password = "synthetic-android-password", notes = "Solo datos de prueba",
                ), key, certificate)
            } else {
                val current = repository.listEntries(listOf(key)).entries.singleOrNull { it.id == recordId }
                    ?: error("synthetic_sync_record_unavailable")
                check(current.isEditable) { "synthetic_sync_record_read_only" }
                when (action) {
                    "edit" -> repository.save(LocalVaultEntry(
                        current.id, current.revision, current.title, current.kind, current.username,
                        if (current.password.endsWith("-edited")) "synthetic-android-password" else "synthetic-android-password-edited",
                        current.urls, current.value, "Editado offline en Android", current.favorite,
                        current.trashed, current.expectedSyncHeads,
                    ), key, certificate)
                    "delete" -> repository.delete(current)
                    else -> error("synthetic_sync_action_invalid")
                }
            }
        }
    }

    private fun <T> withRepository(peer: DeviceId, binding: DebugSyncLedgerBinding,
        block: (SyncedVaultRepository, org.kryptopass.openpgp.UnlockedOpenPgpKey, ByteArray) -> T,
    ): T = withIdentity(peer) { identity ->
        val fixture = loadFixture()
        val bytes = fixture.keyBytes
        val password = fixture.manifest.passphrase.toCharArray()
        try {
            val certificate = engine.derivePublicCertificate(bytes)
            try {
                engine.unlockPrivateKey(bytes, password, fixture.manifest.fingerprint).use { key ->
                    block(SyncedVaultRepository(binding.ledger, PairingSyncIdentity(identity), binding.trust,
                        syncPublicIdentity(identity.publicIdentity()).deviceId, VAULT_ID, fixture.manifest.fingerprint), key, certificate)
                }
            } finally { certificate.fill(0) }
        } finally { bytes.fill(0); password.fill('\u0000') }
    }

    private fun openBinding(identity: LabIdentity, create: Boolean): DebugSyncLedgerBinding {
        cachedBinding?.let { return it }
        val fingerprint = loadFixtureManifest().fingerprint
        val local = syncPublicIdentity(identity.publicIdentity())
        val peers = DebugTrustRepository(context, profile, local.deviceId.toByteArray())
        peers.validateExistingProfile()
        val trust = PairingSyncTrustSource(local, peers)
        val path = File(context.noBackupFilesDir, "kryptopass-sync-ledgers-v1/kryptopass-sync-ledger-v1-$NAMESPACE.db")
        val database = if (create && !regularExists(path)) AndroidSyncLedgerStore.create(context, NAMESPACE, VAULT_ID)
            else AndroidSyncLedgerStore.openExisting(context, NAMESPACE, VAULT_ID)
        try {
            val binding = DebugSyncLedgerBinding(SyncLedger(database, trust), trust, fingerprint.decodeHex())
            store = database
            cachedBinding = binding
            return binding
        } catch (failure: Exception) { database.close(); throw failure }
    }

    private fun <T> withIdentity(peer: DeviceId, block: (LabIdentity) -> T): T {
        check(!closed && !optInsStopped) { "synthetic_sync_closed" }
        val identity = when (val result = DebugPairingIdentityStore(context).loadExisting(profile)) {
            is SecurityResult.Success -> result.value
            is SecurityResult.Failure -> error("synthetic_sync_profile_unavailable")
        }
        identity.use {
            val localId = identity.publicIdentity().deviceId()
            val peers = try { DebugTrustRepository(context, profile, localId) } finally { localId.fill(0) }
            peers.validateExistingProfile()
            check(peers.lookupTrustedPeer(peer.copyBytes()) != null) { "synthetic_sync_peer_not_trusted" }
            return block(identity)
        }
    }

    private fun loadFixture(): SyntheticSyncFixture {
        val manifest = loadFixtureManifest()
        val bytes = context.assets.open("synthetic-sync-v1/secret-key.pgp").use { it.readBytes() }
        if (bytes.size.toLong() != manifest.size ||
            MessageDigest.getInstance("SHA-256").digest(bytes).toByteString().hex() != manifest.sha256
        ) {
            bytes.fill(0)
            error("synthetic_fixture_metadata_mismatch")
        }
        return SyntheticSyncFixture(manifest, bytes)
    }

    private fun loadFixtureManifest(): SyntheticSyncFixtureManifest {
        val bytes = context.assets.open("synthetic-sync-v1/fixture.json").use { it.readBytes() }
        check(bytes.isNotEmpty() && bytes.size <= MAX_FIXTURE_MANIFEST_BYTES)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val fixtureId = json.getString("fixture_id")
        val fingerprint = json.getString("fingerprint").uppercase(Locale.ROOT)
        val sha256 = json.getString("sha256")
        val size = json.getLong("size")
        val passphrase = json.getString("passphrase")
        val warning = json.getString("warning").uppercase(Locale.ROOT)
        check(fixtureId == FIXTURE_ID)
        check(fingerprint.matches(Regex("(?:[0-9A-F]{40}|[0-9A-F]{64})")))
        check(sha256.matches(Regex("[0-9a-f]{64}")))
        check(size in 1..MAX_FIXTURE_KEY_BYTES.toLong())
        check(passphrase.isNotEmpty() && passphrase.length <= MAX_FIXTURE_PASSPHRASE_CHARS)
        check("PUBLIC SYNTHETIC" in warning && "NEVER USE" in warning)
        return SyntheticSyncFixtureManifest(fingerprint, sha256, size, passphrase)
    }

    private fun marker(peer: DeviceId, createDirectory: Boolean): File {
        val directory = markerDirectory(createDirectory)
        return File(directory, peer.copyBytes().toByteString().hex() + ".bind")
    }

    private fun markerDirectory(createDirectory: Boolean): File {
        val namespace = if (profile.value == DebugPairingIdentityStore.EMULATOR_PROFILE_NAME) {
            "kryptopass-synthetic-sync-v1"
        } else {
            "kryptopass-synthetic-sync-v1-${profile.value}"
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

    private fun clearMarkers() {
        val directory = markerDirectory(createDirectory = false)
        if (!directory.exists()) return
        val markers = checkNotNull(directory.listFiles()) { "synthetic_sync_binding_cleanup_failed" }
            .filter { it.name.matches(Regex("[0-9a-f]{64}\\.bind(?:\\.(?:new|bak))?")) }
        deleteMarkers(markers)
    }

    private fun deleteMarkers(markers: List<File>) {
        val existing = markers.filter(::regularExists)
        existing.forEach { check(it.delete()) { "synthetic_sync_binding_cleanup_failed" } }
    }

    private fun checkNoPendingMarker(marker: File) {
        check(!regularExists(File(marker.path + ".new")) && !regularExists(File(marker.path + ".bak"))) {
            "synthetic_sync_binding_incomplete"
        }
    }

    /** The caller must drain sessions borrowing the binding before releasing this store. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cachedBinding = null
        store?.close()
        store = null
    }

    private fun markerBytes(identity: LabIdentity, peer: DeviceId): ByteArray =
        ("KryptoPass PUBLIC synthetic vault v1\n" +
            identity.publicIdentity().deviceId().toByteString().hex() + "\n" +
            peer.copyBytes().toByteString().hex() + "\n").toByteArray(Charsets.US_ASCII)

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
        val VAULT_ID: ByteString = "5c0aa36054c34b7caa4edcf63cdd8c27".decodeHex()
        private const val NAMESPACE = "synthetic-sync-v1"
        private const val FIXTURE_ID = "kp-synthetic-key-v1"
        private const val MAX_FIXTURE_MANIFEST_BYTES = 8 * 1024
        private const val MAX_FIXTURE_KEY_BYTES = 1024 * 1024
        private const val MAX_FIXTURE_PASSPHRASE_CHARS = 1024
    }
}

private data class SyntheticSyncFixtureManifest(
    val fingerprint: String,
    val sha256: String,
    val size: Long,
    val passphrase: String,
)

private data class SyntheticSyncFixture(
    val manifest: SyntheticSyncFixtureManifest,
    val keyBytes: ByteArray,
)
