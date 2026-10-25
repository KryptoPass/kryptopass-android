package org.kryptopass.android.vault

import org.kryptopass.android.sync.SyncActivity
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.net.Uri
import android.os.SystemClock
import androidx.biometric.BiometricPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.storage.AddIdentityOutcome
import org.kryptopass.android.vault.storage.OpenPgpKeyRing
import org.kryptopass.android.vault.storage.ProtectedKeyBlock
import org.kryptopass.android.vault.storage.StoredOpenPgpIdentity
import org.kryptopass.android.vault.storage.wipeAll
import org.kryptopass.android.vault.storage.VaultCiphertextRepository
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.openpgp.OpenPgpKeySummary
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.keyring.InvalidInput
import org.kryptopass.keyring.Keyring
import org.kryptopass.keyring.KeyringError
import org.kryptopass.keyring.KeyringException
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import javax.crypto.Cipher

class LocalVaultSnapshot(
    val ready: Boolean = false,
    /** The phone's primary identity (the first one stored). */
    val key: OpenPgpKeySummary? = null,
    val importCandidate: OpenPgpKeySummary? = null,
    val unlocked: Boolean = false,
    val busy: Boolean = false,
    val entries: List<LocalVaultEntry> = emptyList(),
    val unsupportedEntryCount: Int = 0,
    val error: String? = null,
    /** Decoded icon images by SHA-256, in memory only; dropped when the vault locks. */
    val iconImages: Map<String, Bitmap> = emptyMap(),
    /** Every held private identity in stored order; [key] is the first. */
    val keys: List<OpenPgpKeySummary> = emptyList(),
    /** Fingerprints of the identities currently opened; a held identity not listed is locked. */
    val openFingerprints: Set<String> = emptySet(),
) {
    override fun toString() = "LocalVaultSnapshot(<redacted>)"
}

typealias AuthenticateVault = suspend (BiometricPrompt.CryptoObject) -> Cipher?

/** Owns one foreground unlock session. No passphrase or decrypted projection is persisted. */
class LocalVaultController(context: Context) : AutoCloseable {
    private val context = context.applicationContext
    private val engine = OpenPgpEngine()
    private val keyRing = OpenPgpKeyRing(this.context)
    private val repository = VaultCiphertextRepository(this.context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(LocalVaultSnapshot())
    val state = mutable.asStateFlow()
    private val boundary = Any()
    @Volatile private var generation = 0L
    private var identities: List<StoredOpenPgpIdentity> = emptyList()
    /** The primary identity: the first one stored. */
    private val identity: StoredOpenPgpIdentity? get() = identities.firstOrNull()
    /** The key that encrypts new entries; unrelated to which records Sync exchanges. */
    private val defaultIdentity: StoredOpenPgpIdentity?
        get() {
            val wanted = DefaultKeyPreference.resolve(context, identities.map { it.fingerprint })
            return identities.firstOrNull { it.fingerprint == wanted } ?: identity
        }

    /** Fingerprint of the key used for new entries, or null without keys. */
    fun defaultFingerprint(): String? = synchronized(boundary) { defaultIdentity?.fingerprint }

    /** Makes [fingerprint] the key for new entries. Existing records and Sync are untouched. */
    fun setDefaultKey(fingerprint: String): Boolean = synchronized(boundary) {
        if (closed || identities.none { it.fingerprint == fingerprint }) return@synchronized false
        DefaultKeyPreference.save(context, fingerprint)
    }

    /** A legacy ledger belongs to the first stored key; an adopted one only needs some held key. */
    private fun repositoryFitsKeys(repository: SyncedVaultRepository): Boolean =
        if (repository.legacyBinding) identity?.fingerprint == repository.openPgpFingerprint else identities.isNotEmpty()
    /** Keys opened by the last unlock; may omit identities whose passphrase differs. */
    private var unlockedKeys: List<UnlockedOpenPgpKey> = emptyList()
    private var openingKeys: List<UnlockedOpenPgpKey> = emptyList()
    private var stagedKey: ByteArray? = null
    private var syncedRepository: SyncedVaultRepository? = null
    private var syncAuthorityCommitted = false
    @Volatile private var loadedSyncRevisionCount = -1
    @Volatile private var closed = false
    /** Display copies of icon images; never written to disk. */
    private val iconCache = object : LruCache<String, Bitmap>(MAX_ICON_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    init { refresh() }

    /** Opts this controller into the supplied ledger while it is locked and idle. */
    fun bindSyncedRepository(repository: SyncedVaultRepository): Boolean = synchronized(boundary) {
        if (closed || mutable.value.busy || unlockedKeys.isNotEmpty() || !mutable.value.ready) return@synchronized false
        if (!repositoryFitsKeys(repository)) return@synchronized false
        val current = syncedRepository
        if (current != null && current !== repository) return@synchronized false
        syncedRepository = repository
        true
    }

    /** Drops only the controller's optional backend binding; it never removes ledger data. */
    fun unbindSyncedRepository(): Boolean = synchronized(boundary) {
        if (closed || mutable.value.busy || unlockedKeys.isNotEmpty() || syncAuthorityCommitted) return@synchronized false
        syncedRepository = null
        true
    }

    fun hasSyncedRepository(): Boolean = synchronized(boundary) { syncedRepository != null }

    /** Opaque ID of the ledger the vault currently reads, or null while none is attached. */
    fun syncedVaultId(): okio.ByteString? = synchronized(boundary) { syncedRepository?.localVaultId }

    /** Public certificate of the stored identity, for display and export; null without a key. */
    fun publicCertificate(): ByteArray? = synchronized(boundary) { identity?.publicCertificate }

    /**
     * Makes [repository] the vault's authority after the user enabled Sync. When the vault is
     * unlocked, rows of the local SQLite vault first move into the still empty ledger, so the
     * Desktop receives them and nothing stays behind in the old store.
     */
    fun attachSyncedRepository(repository: SyncedVaultRepository, onAttached: () -> Unit = {}) = operation { epoch ->
        val stored = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
        if (!repositoryFitsKeys(repository)) {
            throw VaultFailure("La bóveda Sync configurada no corresponde a esta clave.")
        }
        val keys = synchronized(boundary) {
            val current = syncedRepository
            if (current != null && current !== repository && current.legacyBinding && repository.legacyBinding) {
                throw VaultFailure("Ya hay otra bóveda Sync vinculada.")
            }
            if (current != null && current !== repository) loadedSyncRevisionCount = -1
            syncedRepository = repository
            unlockedKeys
        }
        if (keys.isNotEmpty()) {
            val projection = withContext(Dispatchers.IO) {
                ensureCurrent(epoch)
                if (!repository.hasRevisions() && this@LocalVaultController.repository.listIds().required().isNotEmpty()) {
                    repository.migrateLegacyVault(this@LocalVaultController.repository, primaryKey(keys, stored))
                }
                markSyncAuthorityCommitted(epoch)
                loadEntries(keys, stored.fingerprint, repository, epoch)
            }
            synchronized(boundary) {
                ensureCurrent(epoch)
                mutable.value = snapshot(
                    entries = projection.entries,
                    unsupportedEntryCount = projection.unsupportedEntryCount,
                    iconImages = projection.icons,
                )
            }
        }
        onAttached()
    }

    /** Rereads the open vault when Sync stored revisions since the last projection. */
    fun reloadIfLedgerChanged() {
        val selected = synchronized(boundary) {
            if (closed || mutable.value.busy || unlockedKeys.isEmpty()) return
            syncedRepository ?: return
        }
        scope.launch {
            val count = try { withContext(Dispatchers.IO) { selected.revisionCount() } } catch (failure: Exception) {
                android.util.Log.w("KryptoPassVault", "Ledger revision count failed error=${failure.javaClass.simpleName}", failure)
                return@launch
            }
            if (count == loadedSyncRevisionCount) return@launch
            android.util.Log.i("KryptoPassVault", "Ledger changed; reloading vault loaded=$loadedSyncRevisionCount now=$count")
            operation { epoch ->
                val stored = identity ?: return@operation
                val keys = synchronized(boundary) { unlockedKeys }.takeIf { it.isNotEmpty() } ?: return@operation
                val projection = withContext(Dispatchers.IO) {
                    ensureCurrent(epoch)
                    loadEntries(keys, stored.fingerprint, selected, epoch)
                }
                synchronized(boundary) {
                    ensureCurrent(epoch)
                    mutable.value = snapshot(
                        entries = projection.entries,
                        unsupportedEntryCount = projection.unsupportedEntryCount,
                        iconImages = projection.icons,
                    )
                }
            }
        }
    }

    fun refresh() = operation { epoch ->
        val stored = withContext(Dispatchers.IO) { keyRing.readIdentities().required() }
        val summaries = withContext(Dispatchers.Default) { stored.map { summarize(it) } }
        if (stored.isEmpty()) {
            val remaining = withContext(Dispatchers.IO) { repository.listIds().required() }
            if (remaining.isNotEmpty()) throw VaultFailure("Falta la clave de una bóveda existente. No se reemplazará automáticamente.")
        }
        synchronized(boundary) {
            if (epoch == generation && !closed) {
                // Rereading the same identities must not hide an open vault: the unlocked keys
                // stay valid, so only a different (or removed) set resets the state.
                val sameIdentity = stored.isNotEmpty() &&
                    stored.map { it.fingerprint } == identities.map { it.fingerprint }
                identities = stored
                if (sameIdentity && unlockedKeys.isNotEmpty()) {
                    android.util.Log.i("KryptoPassVault", "Vault refresh kept the open vault")
                    mutable.value = snapshot(unlocked = true, key = summaries.firstOrNull(), keys = summaries)
                } else {
                    if (unlockedKeys.isNotEmpty()) {
                        android.util.Log.i("KryptoPassVault", "Vault refresh found other identities, locking")
                        unlockedKeys.forEach { it.close() }
                        unlockedKeys = emptyList()
                    }
                    mutable.value = LocalVaultSnapshot(ready = true, key = summaries.firstOrNull(), keys = summaries)
                }
            }
        }
    }

    private fun summarize(stored: StoredOpenPgpIdentity): OpenPgpKeySummary {
        val certificate = stored.publicCertificate
        return try {
            engine.inspectPublicCertificate(certificate).also { summary ->
                require(summary.fingerprint == stored.fingerprint && summary.canEncrypt)
            }.copy(
                // The store only accepts a passphrase-protected private key, sealed
                // separately; the public certificate alone would report neither.
                hasSecretKey = true,
                isPassphraseProtected = true,
            )
        } finally { certificate.fill(0) }
    }

    /** The unlocked session of the primary identity, which the legacy SQLite vault needs. */
    private fun primaryKey(keys: List<UnlockedOpenPgpKey>, primary: StoredOpenPgpIdentity): UnlockedOpenPgpKey =
        keys.firstOrNull { it.fingerprint == primary.fingerprint }
            ?: throw VaultFailure("La clave principal no se abrió con esa contraseña.")

    fun stageImport(uri: Uri) = operation { epoch ->
        val bytes = withContext(Dispatchers.IO) {
            val buffer = ByteArray(MAX_KEY_BYTES + 1)
            try {
                val count = context.contentResolver.openInputStream(uri)?.use { input ->
                    var size = 0
                    while (size < buffer.size) {
                        val read = input.read(buffer, size, buffer.size - size)
                        if (read < 0) break
                        if (read == 0) throw VaultFailure("No se pudo leer el archivo.")
                        size += read
                    }
                    size
                } ?: throw VaultFailure("No se pudo abrir el archivo.")
                if (count !in 1..MAX_KEY_BYTES) throw VaultFailure("El archivo de clave supera 1 MiB o está vacío.")
                buffer.copyOf(count)
            } finally { buffer.fill(0) }
        }
        var retained = false
        try {
            val summary = withContext(Dispatchers.Default) { engine.inspectPrivateKey(bytes) }
            synchronized(boundary) {
                if (identities.any { it.fingerprint == summary.fingerprint }) {
                    throw VaultFailure("Este teléfono ya tiene esa clave.")
                }
                if (identities.size >= OpenPgpKeyRing.MAX_IDENTITIES) throw VaultFailure("Límite de claves alcanzado.")
                if (epoch == generation && !closed) {
                    stagedKey?.fill(0)
                    stagedKey = bytes
                    retained = true
                    mutable.value = snapshot(candidate = summary)
                }
            }
        } finally { if (!retained) bytes.fill(0) }
    }

    fun cancelImport() = synchronized(boundary) {
        stagedKey?.fill(0)
        stagedKey = null
        mutable.value = snapshot(candidate = null)
    }

    fun importKey(passphrase: CharArray, authenticate: AuthenticateVault) = operation(passphrase) { epoch ->
        val candidate = mutable.value.importCandidate ?: throw VaultFailure("Elige primero un archivo de clave.")
        val bytes = synchronized(boundary) { stagedKey?.copyOf() }
            ?: throw VaultFailure("Vuelve a elegir el archivo de clave.")
        var key: UnlockedOpenPgpKey? = null
        var transferred = false
        try {
            try {
                key = withContext(Dispatchers.Default) { engine.unlockPrivateKey(bytes, passphrase, candidate.fingerprint) }
            } finally { passphrase.fill('\u0000') }
            synchronized(boundary) {
                ensureCurrent(epoch)
                openingKeys = listOfNotNull(key)
            }
            val certificate = withContext(Dispatchers.Default) { engine.derivePublicCertificate(bytes) }
            try {
                ensureCurrent(epoch)
                // Create-only: a held identity is never replaced or modified by an import.
                when (val outcome = keyRing.addIdentity(
                    protectedKey = bytes,
                    publicCertificate = certificate,
                    fingerprint = candidate.fingerprint,
                    authenticate = { crypto -> authenticate(crypto) },
                    beforeCommit = { synchronized(boundary) { ensureCurrent(epoch) } },
                )) {
                    AddIdentityOutcome.Added -> Unit
                    AddIdentityOutcome.Cancelled -> throw VaultFailure("Importación cancelada.")
                    is AddIdentityOutcome.Refused -> throw VaultFailure(outcome.reason.message)
                    is AddIdentityOutcome.Failed -> throw VaultFailure(securityMessage(outcome.code))
                }
            } finally { certificate.fill(0) }
            val stored = withContext(Dispatchers.IO) { keyRing.readIdentities().required() }
            if (stored.none { it.fingerprint == candidate.fingerprint }) {
                throw VaultFailure("No se pudo comprobar la clave guardada.")
            }
            val summaries = withContext(Dispatchers.Default) { stored.map { summarize(it) } }
            synchronized(boundary) {
                ensureCurrent(epoch)
                val first = identities.isEmpty()
                identities = stored
                stagedKey?.fill(0)
                stagedKey = null
                if (first) {
                    unlockedKeys.forEach { it.close() }
                    unlockedKeys = listOfNotNull(key)
                    transferred = true
                    mutable.value = LocalVaultSnapshot(
                        ready = true, key = summaries.firstOrNull(), unlocked = true, keys = summaries,
                        openFingerprints = unlockedKeys.map { it.fingerprint }.toSet(),
                    )
                } else {
                    // An additional identity: lock so the next unlock opens every key together.
                    unlockedKeys.forEach { it.close() }
                    unlockedKeys = emptyList()
                    mutable.value = LocalVaultSnapshot(ready = true, key = summaries.firstOrNull(), keys = summaries)
                }
            }
        } finally {
            bytes.fill(0)
            synchronized(boundary) {
                if (openingKeys.any { it === key }) openingKeys = emptyList()
            }
            if (!transferred) key?.close()
        }
    }

    fun unlock(passphrase: CharArray, authenticate: AuthenticateVault) = operation(passphrase) { epoch ->
        val startedAt = SystemClock.elapsedRealtime()
        var phaseStartedAt = startedAt
        fun logPhase(phase: String) {
            val now = SystemClock.elapsedRealtime()
            android.util.Log.i("KryptoPassVault", "Unlock phase=$phase duration_ms=${now - phaseStartedAt}")
            phaseStartedAt = now
        }
        val stored = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
        val pending = withContext(Dispatchers.IO) { keyRing.prepareUnlockAll().required() }
        logPhase("prepare_keystore")
        var keys: List<UnlockedOpenPgpKey> = emptyList()
        var transferred = false
        try {
            ensureCurrent(epoch)
            val cipher = authenticate(pending.cryptoObject) ?: throw VaultFailure("Desbloqueo cancelado.")
            logPhase("biometric")
            val blocks = withContext(Dispatchers.IO) { ensureCurrent(epoch); pending.finish(cipher).required() }
            logPhase("read_protected_key")
            try {
                keys = withContext(Dispatchers.Default) { openAll(blocks, passphrase) }
            } finally { blocks.wipeAll(); passphrase.fill('\u0000') }
            logPhase("openpgp_key")
            val selectedSyncRepository = synchronized(boundary) {
                ensureCurrent(epoch)
                openingKeys = keys
                syncedRepository
            }
            val projection = withContext(Dispatchers.IO) {
                if (selectedSyncRepository == null) {
                    loadEntries(keys, stored.fingerprint, null, epoch)
                } else {
                    try {
                        ensureCurrent(epoch)
                        if (selectedSyncRepository.hasRevisions()) {
                            markSyncAuthorityCommitted(epoch)
                        } else if (this@LocalVaultController.repository.listIds().required().isNotEmpty()) {
                            // An adopted ledger starts empty: move the older local rows in once.
                            keys.firstOrNull { it.fingerprint == stored.fingerprint }?.let { first ->
                                selectedSyncRepository.migrateLegacyVault(this@LocalVaultController.repository, first)
                                markSyncAuthorityCommitted(epoch)
                            }
                        }
                        loadEntries(keys, stored.fingerprint, selectedSyncRepository, epoch)
                    } catch (failure: Exception) {
                        // A failed Sync read must never silently fall back to a stale SQLite view.
                        markSyncAuthorityCommitted(epoch)
                        throw failure
                    }
                }
            }
            logPhase("entries")
            synchronized(boundary) {
                ensureCurrent(epoch)
                unlockedKeys.forEach { it.close() }
                unlockedKeys = keys
                transferred = true
                if (selectedSyncRepository != null && projection.entries.isNotEmpty()) {
                    syncAuthorityCommitted = true
                }
                mutable.value = snapshot(
                    unlocked = true,
                    entries = projection.entries,
                    unsupportedEntryCount = projection.unsupportedEntryCount,
                    iconImages = projection.icons,
                )
            }
            android.util.Log.i("KryptoPassVault", "Unlock complete duration_ms=${SystemClock.elapsedRealtime() - startedAt} entries=${projection.entries.size} keys=${keys.size}/${identities.size}")
        } finally {
            pending.close()
            synchronized(boundary) {
                if (openingKeys === keys) openingKeys = emptyList()
            }
            if (!transferred) keys.forEach { it.close() }
        }
    }

    /**
     * Opens every block with the one entered passphrase. A key that does not open with it stays
     * locked (its records show as unavailable); the unlock fails only when no key opens.
     */
    private fun openAll(blocks: List<ProtectedKeyBlock>, passphrase: CharArray): List<UnlockedOpenPgpKey> {
        val opened = ArrayList<UnlockedOpenPgpKey>(blocks.size)
        var firstFailure: OpenPgpException? = null
        try {
            for (block in blocks) {
                try {
                    opened += engine.unlockPrivateKey(block.bytes, passphrase, block.fingerprint)
                } catch (failure: OpenPgpException) {
                    android.util.Log.w("KryptoPassVault", "Identity not opened code=${failure.code}")
                    if (firstFailure == null) firstFailure = failure
                }
            }
        } catch (failure: Throwable) {
            opened.forEach { it.close() }
            throw failure
        }
        if (opened.isEmpty()) throw firstFailure ?: VaultFailure("No se pudo abrir ninguna clave.")
        return opened
    }

    /**
     * Normalizes a picked photo off the main thread for the icon editor. The image never reaches
     * disk; [onResult] gets null, after [onError], when it cannot be used.
     */
    fun normalizeIcon(uri: android.net.Uri, onError: (String) -> Unit = {}, onResult: (NormalizedIcon?) -> Unit) {
        scope.launch {
            val icon = try {
                withContext(Dispatchers.Default) { VaultIconAssets.normalize(context, uri) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w(
                    "KryptoPassIcons",
                    "Icon normalization failed reason=${failure.message ?: failure.javaClass.simpleName}",
                )
                onError(
                    when (failure.message) {
                        "icon_input_size" -> "La imagen supera 4 MiB."
                        "icon_animated" -> "Las imágenes animadas no se admiten como icono."
                        else -> "No se pudo usar esa imagen como icono."
                    },
                )
                null
            }
            onResult(icon)
        }
    }

    /**
     * Saves [entry]. When it uses a new image icon, [iconPng] carries the normalized PNG; the
     * asset is published first so no device sees an object whose image is missing.
     */
    fun save(entry: LocalVaultEntry, iconPng: ByteArray? = null, onSaved: () -> Unit = {}) = operation { epoch ->
        val stored = identity ?: throw VaultFailure("Importa primero tu clave.")
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda para guardar.")
        // An existing entry keeps the key recorded in its envelope; a new one uses the default key.
        val target = entry.keyFingerprint?.let { wanted ->
            identities.firstOrNull { it.fingerprint == wanted }
                ?: throw VaultFailure("Esta credencial usa una clave que este teléfono no tiene.")
        } ?: defaultIdentity ?: stored
        if (!entry.isEditable) {
            throw VaultFailure(when {
                entry.isTombstone -> "Esta credencial fue eliminada en una revisión Sync y no se puede editar."
                entry.hasConflict -> "Hay varias ramas para esta credencial. No se editará hasta resolver el conflicto."
                !entry.contentSupported || entry.kind == LocalEntryKind.UNSUPPORTED ->
                    "Este contenido incluye campos que Android todavía no puede editar; se conserva cifrado sin cambios."
                else -> "Esta credencial no se puede editar en su estado actual."
            })
        }
        val selectedSyncRepository = synchronized(boundary) { syncedRepository }
        val projection = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            if (selectedSyncRepository != null) {
                val certificate = target.publicCertificate
                val targetCertificate = target.publicCertificate
                try {
                    synchronized(boundary) { ensureCurrent(epoch) }
                    val icon = entry.icon
                    if (icon is VaultIcon.Image && iconPng != null) {
                        require(VaultIconAssets.sha256Hex(iconPng) == icon.sha256) { "vault_icon_mismatch" }
                        selectedSyncRepository.writeAsset(iconPng, certificate, target.fingerprint)
                        VaultIconAssets.decodeForDisplay(iconPng)?.let { iconCache.put(icon.sha256, it) }
                    }
                    selectedSyncRepository.save(entry, keys.first(), targetCertificate, target.fingerprint)
                    synchronized(boundary) { syncAuthorityCommitted = true }
                } finally {
                    certificate.fill(0)
                    targetCertificate.fill(0)
                }
            } else {
                if (entry.icon is VaultIcon.Image) {
                    throw VaultFailure("Los iconos con imagen necesitan la bóveda sincronizada con Desktop.")
                }
                if (entry.revision == Long.MAX_VALUE) throw VaultFailure("La revisión local alcanzó su límite.")
                val plaintext = LocalVaultEntryCodec.encode(entry, stored.fingerprint)
                val certificate = stored.publicCertificate
                val ciphertext = try { engine.encrypt(plaintext, certificate, stored.fingerprint) }
                    finally { plaintext.fill(0); certificate.fill(0) }
                try {
                    synchronized(boundary) {
                        ensureCurrent(epoch)
                        repository.put(entry.id, entry.revision.takeIf { it > 0 }, ciphertext).required()
                    }
                } finally { ciphertext.fill(0) }
            }
            loadEntries(keys, stored.fingerprint, selectedSyncRepository, epoch)
        }
        synchronized(boundary) {
            ensureCurrent(epoch)
            mutable.value = snapshot(
                entries = projection.entries,
                unsupportedEntryCount = projection.unsupportedEntryCount,
                iconImages = projection.icons,
            )
        }
        onSaved()
    }

    /**
     * Explicitly migrates current legacy rows into the bound empty ledger. The caller must first
     * unlock through the normal Keystore/biometric flow; this operation prompts for nothing new.
     */
    fun migrateLegacyVaultToSync(onMigrated: (LegacyVaultMigrationResult) -> Unit = {}) = operation { epoch ->
        val selectedSyncRepository = synchronized(boundary) { syncedRepository }
            ?: throw VaultFailure("Configura primero un destino Sync para migrar la bóveda.")
        val stored = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda antes de migrarla.")
        val key = primaryKey(keys, stored)
        val result = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            try {
                if (selectedSyncRepository.hasRevisions()) markSyncAuthorityCommitted(epoch)
                selectedSyncRepository.migrateLegacyVault(repository, key).also {
                    markSyncAuthorityCommitted(epoch)
                }
            } catch (failure: Exception) {
                // A concurrent Sync commit, or an unreadable target, must not re-enable the backup.
                val targetHasRevisions = try {
                    selectedSyncRepository.hasRevisions()
                } catch (_: Exception) {
                    true
                }
                if (targetHasRevisions) markSyncAuthorityCommitted(epoch)
                throw failure
            }
        }
        val projection = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            loadEntries(keys, stored.fingerprint, selectedSyncRepository, epoch)
        }
        synchronized(boundary) {
            ensureCurrent(epoch)
            syncAuthorityCommitted = true
            mutable.value = snapshot(
                entries = projection.entries,
                unsupportedEntryCount = projection.unsupportedEntryCount,
                iconImages = projection.icons,
            )
        }
        onMigrated(result)
    }

    /**
     * Opens one identity with its own passphrase, e.g. a key whose passphrase differs from the one
     * used for the rest. Other open keys stay open; a wrong passphrase leaves this one locked.
     */
    fun unlockKey(fingerprint: String, passphrase: CharArray, authenticate: AuthenticateVault) =
        operation(passphrase) { epoch ->
            val primary = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
            if (identities.none { it.fingerprint == fingerprint }) throw VaultFailure("Esa clave ya no está en este teléfono.")
            if (unlockedKeys.any { it.fingerprint == fingerprint }) return@operation
            val blocks = readProtectedKeyBlocks(authenticate, epoch)
            var key: UnlockedOpenPgpKey? = null
            var transferred = false
            try {
                try {
                    val block = blocks.firstOrNull { it.fingerprint == fingerprint }
                        ?: throw VaultFailure("La clave guardada no coincide con esta operación.")
                    key = withContext(Dispatchers.Default) { engine.unlockPrivateKey(block.bytes, passphrase, fingerprint) }
                } finally { blocks.wipeAll(); passphrase.fill('\u0000') }
                val opened = checkNotNull(key)
                val keys = synchronized(boundary) {
                    ensureCurrent(epoch)
                    openingKeys = listOf(opened)
                    unlockedKeys + opened
                }
                val selectedSyncRepository = synchronized(boundary) { syncedRepository }
                val projection = if (selectedSyncRepository != null || keys.any { it.fingerprint == primary.fingerprint }) {
                    withContext(Dispatchers.IO) { loadEntries(keys, primary.fingerprint, selectedSyncRepository, epoch) }
                } else null
                synchronized(boundary) {
                    ensureCurrent(epoch)
                    unlockedKeys = keys
                    transferred = true
                    mutable.value = if (projection != null) {
                        snapshot(
                            unlocked = true,
                            entries = projection.entries,
                            unsupportedEntryCount = projection.unsupportedEntryCount,
                            iconImages = projection.icons,
                        )
                    } else {
                        snapshot(unlocked = true)
                    }
                }
            } finally {
                synchronized(boundary) { if (openingKeys.any { it === key }) openingKeys = emptyList() }
                if (!transferred) key?.close()
            }
        }

    /**
     * Removes one private identity from this phone only: its sealed secret and stored certificate.
     * Nothing is revoked or published, Desktop and GnuPG are untouched, vault entries and ledger
     * history stay. Records sealed to it show as unavailable until the key is received again.
     * Removing the primary promotes the next identity in stored order. Needs one biometric operation
     * (two when other identities remain, because the keyring is rewritten without it).
     */
    fun removeKey(fingerprint: String, authenticate: AuthenticateVault, onRemoved: () -> Unit = {}) = operation { epoch ->
        if (identities.none { it.fingerprint == fingerprint }) throw VaultFailure("Esa clave ya no está en este teléfono.")
        val blocks = readProtectedKeyBlocks(authenticate, epoch)
        try {
            if (identities.size == 1) {
                withContext(Dispatchers.IO) { ensureCurrent(epoch); keyRing.removeAll().required() }
            } else {
                val pending = withContext(Dispatchers.IO) { keyRing.prepareRemove(blocks, fingerprint).required() }
                try {
                    val cipher = authenticate(pending.cryptoObject) ?: throw VaultFailure("Operación cancelada. No se quitó nada.")
                    withContext(Dispatchers.IO) { ensureCurrent(epoch); pending.finish(cipher).required() }
                } finally { pending.close() }
            }
        } finally { blocks.wipeAll() }
        android.util.Log.i("KryptoPassVault", "Identity removed from this phone remaining=${identities.size - 1}")
        val stored = withContext(Dispatchers.IO) { keyRing.readIdentities().required() }
        val summaries = withContext(Dispatchers.Default) { stored.map { summarize(it) } }
        synchronized(boundary) {
            // Not ensureCurrent: the removal already happened, so the state must follow it.
            identities = stored
            openingKeys.forEach { it.close() }
            openingKeys = emptyList()
            unlockedKeys.forEach { it.close() }
            unlockedKeys = emptyList()
            iconCache.evictAll()
            // Only a legacy ledger depends on a key: its ID was derived from the first one. An adopted
            // ledger has an opaque ID, so removing any key leaves the binding and its data alone.
            val bound = syncedRepository
            if (bound != null && bound.legacyBinding && bound.openPgpFingerprint != stored.firstOrNull()?.fingerprint) {
                syncedRepository = null
            }
            mutable.value = LocalVaultSnapshot(ready = true, key = summaries.firstOrNull(), keys = summaries)
        }
        onRemoved()
    }

    fun lock() = synchronized(boundary) {
        generation++
        mutable.value = LocalVaultSnapshot(
            ready = mutable.value.ready && !mutable.value.busy,
            key = mutable.value.key,
            keys = mutable.value.keys,
        )
        openingKeys.forEach { it.close() }
        openingKeys = emptyList()
        unlockedKeys.forEach { it.close() }
        unlockedKeys = emptyList()
        stagedKey?.fill(0)
        stagedKey = null
        iconCache.evictAll()
    }

    override fun close() {
        lock()
        synchronized(boundary) { closed = true }
        scope.coroutineContext[Job]?.invokeOnCompletion { repository.close() }
        scope.cancel()
    }

    private data class VaultProjection(
        val entries: List<LocalVaultEntry>,
        val unsupportedEntryCount: Int,
        val icons: Map<String, Bitmap> = emptyMap(),
    )

    /**
     * Decrypts and decodes the icon images the visible entries reference. Assets have their own
     * memory budget (the LRU cache) and never count against the vault's open limit. A missing or
     * invalid asset only falls back to the automatic icon.
     */
    private fun loadIcons(
        entries: List<LocalVaultEntry>,
        keys: List<UnlockedOpenPgpKey>,
        repository: SyncedVaultRepository,
        epoch: Long,
    ): Map<String, Bitmap> {
        val wanted = entries.asSequence()
            .filter { !it.isTombstone }
            .mapNotNull { (it.icon as? VaultIcon.Image)?.sha256 }
            .distinct()
            .toList()
        var missing = 0
        for (sha in wanted) {
            ensureCurrent(epoch)
            if (iconCache.get(sha) != null) continue
            val png = try {
                repository.readAsset(sha, keys)
            } catch (failure: Exception) {
                android.util.Log.w(
                    "KryptoPassIcons",
                    "Icon asset read failed reason=${failure.message ?: failure.javaClass.simpleName}",
                )
                null
            }
            if (png == null) {
                missing++
                continue
            }
            val bitmap = try {
                VaultIconAssets.decodeForDisplay(png)
            } catch (failure: Exception) {
                android.util.Log.w("KryptoPassIcons", "Icon decode failed reason=${failure.message}")
                null
            }
            if (bitmap == null) missing++ else iconCache.put(sha, bitmap)
        }
        if (wanted.isNotEmpty()) {
            android.util.Log.i("KryptoPassIcons", "Icons loaded wanted=${wanted.size} missing=$missing")
        }
        return wanted.mapNotNull { sha -> iconCache.get(sha)?.let { sha to it } }.toMap()
    }

    /** Names and key IDs of every held identity (public data), for precise "why closed" reasons. */
    private fun heldKeyInfos(): List<HeldKeyInfo> = identities.map { stored ->
        val certificate = stored.publicCertificate
        try {
            val name = mutable.value.keys.firstOrNull { it.fingerprint == stored.fingerprint }
                ?.userIds?.firstOrNull()?.substringBefore('<')?.trim()?.takeIf { it.isNotEmpty() }
                ?: "…" + stored.fingerprint.takeLast(8)
            HeldKeyInfo(stored.fingerprint, name, engine.certificateKeyIds(certificate))
        } finally { certificate.fill(0) }
    }

    private fun loadEntries(
        keys: List<UnlockedOpenPgpKey>,
        fingerprint: String,
        selectedSyncRepository: SyncedVaultRepository?,
        epoch: Long,
    ): VaultProjection {
        ensureCurrent(epoch)
        if (selectedSyncRepository != null) {
            SyncActivity.reloadStarted()
            return try {
                loadedSyncRevisionCount = selectedSyncRepository.revisionCount()
                // listEntries checks twice per record; the last projection's size estimates the total.
                val estimate = mutable.value.entries.size.takeIf { it > 0 } ?: loadedSyncRevisionCount
                var checks = 0
                val projection = selectedSyncRepository.listEntries(keys, mutable.value.entries, heldKeys = heldKeyInfos()) {
                    ensureCurrent(epoch)
                    checks++
                    if (checks % 50 == 0) SyncActivity.reloadProgress(checks / 2, estimate)
                }
                val icons = loadIcons(projection.entries, keys, selectedSyncRepository, epoch)
                SyncActivity.reloadFinished(projection.entries.size)
                VaultProjection(projection.entries, projection.unsupportedContentCount, icons)
            } catch (failure: Exception) {
                SyncActivity.reloadFinished(mutable.value.entries.size)
                throw failure
            }
        }
        // The legacy SQLite vault predates multi-key support: it only holds the primary identity.
        val key = keys.firstOrNull { it.fingerprint == fingerprint }
            ?: throw VaultFailure("La clave principal no se abrió con esa contraseña.")
        var total = 0L
        val entries = repository.listIds().required().map { info ->
            ensureCurrent(epoch)
            val stored = repository.get(info.recordId).required()
                ?: throw VaultFailure("La bóveda cambió durante la lectura. Vuelve a desbloquearla.")
            val ciphertext = stored.ciphertext
            val plaintext = try { engine.decrypt(ciphertext, key) } finally { ciphertext.fill(0) }
            try {
                ensureCurrent(epoch)
                total += plaintext.size
                if (total > MAX_OPEN_BYTES) throw VaultFailure("La bóveda supera el límite de memoria de esta versión.")
                LocalVaultEntryCodec.decode(plaintext, info.recordId, info.revision, fingerprint)
            } finally { plaintext.fill(0) }
        }
        return VaultProjection(entries, entries.count { !it.contentSupported })
    }

    private fun operation(passphrase: CharArray = CharArray(0), body: suspend (Long) -> Unit) {
        if (closed || mutable.value.busy) { passphrase.fill('\u0000'); return }
        val epoch = generation
        mutable.value = snapshot(busy = true, error = null)
        scope.launch {
            try {
                body(epoch)
                android.util.Log.i("KryptoPassVault", "Vault operation finished")
            }
            catch (cancelled: CancellationException) {
                android.util.Log.w("KryptoPassVault", "Vault operation cancelled reason=${cancelled.message}")
                throw cancelled
            }
            catch (failure: Exception) {
                android.util.Log.w("KryptoPassVault", "Vault operation failed error=${failure.javaClass.simpleName}", failure)
                synchronized(boundary) {
                    if (epoch == generation && !closed) mutable.value = snapshot(error = safeMessage(failure))
                }
            } finally {
                passphrase.fill('\u0000')
                synchronized(boundary) {
                    if (epoch == generation && !closed) mutable.value = snapshot(busy = false)
                }
            }
        }
    }

    private fun snapshot(
        key: OpenPgpKeySummary? = mutable.value.key,
        candidate: OpenPgpKeySummary? = mutable.value.importCandidate,
        unlocked: Boolean = mutable.value.unlocked,
        busy: Boolean = mutable.value.busy,
        entries: List<LocalVaultEntry> = mutable.value.entries,
        unsupportedEntryCount: Int = mutable.value.unsupportedEntryCount,
        error: String? = mutable.value.error,
        iconImages: Map<String, Bitmap> = mutable.value.iconImages,
        keys: List<OpenPgpKeySummary> = mutable.value.keys,
        openFingerprints: Set<String> = unlockedKeys.map { it.fingerprint }.toSet(),
    ) = LocalVaultSnapshot(
        mutable.value.ready,
        key,
        candidate,
        unlocked,
        busy,
        entries,
        unsupportedEntryCount,
        error,
        iconImages,
        keys,
        openFingerprints,
    )

    private fun ensureCurrent(epoch: Long) {
        if (epoch != generation || closed) throw CancellationException("vault_session_ended")
    }

    private fun markSyncAuthorityCommitted(epoch: Long) {
        synchronized(boundary) {
            if (epoch == generation && !closed) syncAuthorityCommitted = true
        }
    }

    /**
     * Reads every protected block after the biometric prompt of this exact operation (one prompt
     * for the whole set). The caller owns and must wipe the returned blocks; they are never unprotected.
     */
    private suspend fun readProtectedKeyBlocks(authenticate: AuthenticateVault, epoch: Long): List<ProtectedKeyBlock> {
        val pending = withContext(Dispatchers.IO) { keyRing.prepareUnlockAll().required() }
        val cipher = authenticate(pending.cryptoObject) ?: run {
            pending.close()
            throw VaultFailure("Operación cancelada.")
        }
        return withContext(Dispatchers.IO) { ensureCurrent(epoch); pending.finish(cipher).required() }
    }

    /** Reads the primary identity's protected key alone; the caller wipes the returned bytes. */
    private suspend fun readProtectedKey(stored: StoredOpenPgpIdentity, authenticate: AuthenticateVault, epoch: Long): ByteArray {
        val blocks = readProtectedKeyBlocks(authenticate, epoch)
        try {
            val block = blocks.firstOrNull { it.fingerprint == stored.fingerprint }
                ?: throw VaultFailure("La clave guardada no coincide con esta operación.")
            return block.bytes.copyOf()
        } finally {
            blocks.wipeAll()
        }
    }

    /**
     * Edits the stored key with keyring-core and saves the new version of the same identity.
     * The edited key must still pass this app's own OpenPGP checks before it replaces the old
     * one; Desktop only learns about it through an explicit key transfer.
     */
    fun editKey(
        passphrase: CharArray,
        authenticate: AuthenticateVault,
        step: String,
        transform: (Keyring, ByteArray, CharArray) -> ByteArray,
        onSaved: () -> Unit = {},
    ) = operation(passphrase) { epoch ->
        val stored = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
        android.util.Log.i("KryptoPassKeyring", "Key edit started step=$step")
        val blocks = readProtectedKeyBlocks(authenticate, epoch)
        val current = blocks.firstOrNull { it.fingerprint == stored.fingerprint }?.bytes?.copyOf()
            ?: run { blocks.wipeAll(); throw VaultFailure("La clave guardada no coincide con esta operación.") }
        val edited = try {
            withContext(Dispatchers.Default) { transform(Keyring(), current, passphrase.copyOf()) }
        } catch (failure: KeyringException) {
            android.util.Log.w("KryptoPassKeyring", "Key edit failed step=$step error=${failure.error}")
            blocks.wipeAll()
            throw VaultFailure(keyringMessage(failure.error))
        } catch (failure: Exception) {
            blocks.wipeAll()
            throw failure
        } finally {
            current.fill(0)
        }
        try {
            val certificate = withContext(Dispatchers.Default) { engine.derivePublicCertificate(edited) }
            try {
                val summary = withContext(Dispatchers.Default) { engine.inspectPublicCertificate(certificate) }
                if (summary.fingerprint != stored.fingerprint) throw VaultFailure("La clave editada no conserva su huella.")
                val pending = withContext(Dispatchers.IO) {
                    keyRing.prepareReplace(blocks, stored.fingerprint, edited, certificate).required()
                }
                val cipher = authenticate(pending.cryptoObject) ?: run {
                    pending.close()
                    throw VaultFailure("Guardado cancelado. La clave no cambió.")
                }
                withContext(Dispatchers.IO) { ensureCurrent(epoch); pending.finish(cipher).required() }
                android.util.Log.i("KryptoPassKeyring", "Key edit saved step=$step")
                synchronized(boundary) {
                    ensureCurrent(epoch)
                    identities = listOf(StoredOpenPgpIdentity(certificate, stored.fingerprint)) + identities.drop(1)
                    val updated = summary.copy(hasSecretKey = true, isPassphraseProtected = true)
                    mutable.value = snapshot(
                        key = updated,
                        keys = listOf(updated) + mutable.value.keys.drop(1),
                    )
                }
            } finally {
                certificate.fill(0)
            }
        } finally {
            edited.fill(0)
            blocks.wipeAll()
        }
        onSaved()
    }

    /** An armored revocation certificate for safekeeping; the stored key does not change. */
    fun revocationCertificate(passphrase: CharArray, authenticate: AuthenticateVault, onReady: (String) -> Unit) =
        operation(passphrase) { epoch ->
            val stored = identity ?: throw VaultFailure("Importa primero tu clave OpenPGP.")
            val current = readProtectedKey(stored, authenticate, epoch)
            val certificate = try {
                withContext(Dispatchers.Default) { Keyring().revocationCertificate(current, passphrase.copyOf()) }
            } catch (failure: KeyringException) {
                android.util.Log.w("KryptoPassKeyring", "Revocation certificate failed error=${failure.error}")
                throw VaultFailure(keyringMessage(failure.error))
            } finally {
                current.fill(0)
            }
            onReady(certificate)
        }

    /**
     * Reads the protected key for an explicit transfer to Desktop. Runs [send] with bytes the
     * callee must not retain; they are wiped afterwards.
     */
    fun withProtectedKeyForTransfer(
        authenticate: AuthenticateVault,
        fingerprint: String? = null,
        send: (fingerprint: String, key: ByteArray, certificate: ByteArray) -> Unit,
    ) =
        operation { epoch ->
            val stored = (if (fingerprint == null) identity else identities.firstOrNull { it.fingerprint == fingerprint })
                ?: throw VaultFailure("Esa clave ya no está en este teléfono.")
            val current = readProtectedKey(stored, authenticate, epoch)
            val certificate = stored.publicCertificate
            try {
                send(stored.fingerprint, current, certificate)
            } finally {
                current.fill(0)
                certificate.fill(0)
            }
        }

    private fun keyringMessage(error: KeyringError): String = when (error) {
        KeyringError.WrongPassphrase -> "La contraseña de la clave no es correcta."
        is KeyringError.InvalidInput -> when (error.reason) {
            InvalidInput.USER_ID -> "La identidad debe tener entre 1 y 255 bytes y sin caracteres de control."
            InvalidInput.EXPIRY_TOO_FAR -> "La fecha de caducidad está demasiado lejos."
            InvalidInput.PASSPHRASE -> "Escribe una contraseña válida."
            else -> "Los datos de la operación no son válidos."
        }
        KeyringError.UserIdAlreadyPresent -> "La clave ya tiene esa identidad."
        KeyringError.UserIdNotFound -> "Esa identidad no pertenece a la clave."
        KeyringError.UserIdRevoked -> "Esa identidad está revocada."
        KeyringError.SubkeyNotFound -> "Esa subclave no pertenece a la clave."
        KeyringError.AlreadyRevoked -> "Ya estaba revocada."
        KeyringError.NoSecretMaterial -> "Falta la parte privada de la clave."
        KeyringError.MalformedKey -> "La clave guardada no se pudo leer."
        is KeyringError.Failed -> "No se pudo completar la operación con la clave."
    }

    private class VaultFailure(val safeMessage: String) : Exception("vault_operation_failed")

    private fun <T> SecurityResult<T>.required(): T = when (this) {
        is SecurityResult.Success -> value
        is SecurityResult.Failure -> throw VaultFailure(securityMessage(code))
    }

    private fun securityMessage(code: SecurityError): String = when (code) {
        SecurityError.BACKEND_UNAVAILABLE -> "Se necesita biometría fuerte y almacenamiento seguro de hardware compatible."
        SecurityError.KEY_INVALIDATED -> "Android invalidó la clave de protección. Conserva tu respaldo OpenPGP."
        SecurityError.ALREADY_EXISTS -> "Ya existe una clave o un registro. No se reemplazará."
        SecurityError.INVALID_OPERATION -> "El registro cambió. Recarga la bóveda antes de guardar."
        SecurityError.SIZE_LIMIT_EXCEEDED -> "Se superó el límite de almacenamiento o tamaño."
        SecurityError.PROFILE_MISMATCH, SecurityError.KEY_PROFILE_MISMATCH, SecurityError.CORRUPT_RECORD ->
            "La clave o el almacenamiento no corresponden o están dañados. No se reemplazarán automáticamente."
        else -> "No se pudo completar la operación de almacenamiento seguro."
    }

    private fun safeMessage(failure: Exception): String = when (failure) {
        is VaultFailure -> failure.safeMessage
        is SyncedVaultFailure -> failure.safeMessage
        is SyncException -> when (failure.code) {
            SyncError.HEAD_CONFLICT -> "Este elemento cambió en otro dispositivo. Recarga y vuelve a intentarlo."
            SyncError.UNKNOWN_AUTHOR, SyncError.INVALID_SIGNATURE -> "La revisión no pertenece a un dispositivo autorizado."
            SyncError.VAULT_MISMATCH -> "La bóveda Sync configurada no corresponde a esta clave."
            SyncError.LIMIT_EXCEEDED -> "La bóveda supera un límite de esta versión."
            else -> "No se pudo verificar o guardar una revisión Sync."
        }
        is OpenPgpException -> when (failure.code.name) {
            "WRONG_PASSPHRASE" -> "La contraseña de la clave no es correcta."
            "KEY_NOT_PROTECTED" -> "Importa una clave privada protegida con contraseña."
            "PUBLIC_KEY_ONLY" -> "El archivo contiene una clave pública. Necesitas la copia privada protegida."
            "MULTIPLE_KEYS" -> "Elige un archivo con una sola identidad OpenPGP."
            "FINGERPRINT_MISMATCH", "WRONG_RECIPIENT" -> "La clave no corresponde a esta bóveda."
            "INTEGRITY_FAILURE", "DECRYPTION_FAILED", "CIPHERTEXT_NOT_ENCRYPTED" -> "No se pudo verificar o descifrar el contenido."
            "UNSUPPORTED_KEY", "UNSUPPORTED_ALGORITHM", "RECIPIENT_NOT_ENCRYPTION_CAPABLE" -> "La clave o el algoritmo no son compatibles."
            else -> "No se pudo procesar el archivo o contenido OpenPGP."
        }
        is IllegalArgumentException -> "El contenido no cumple el formato o los límites de la bóveda."
        else -> "No se pudo completar la operación. Los detalles sensibles no se registran."
    }

    companion object {
        private const val MAX_KEY_BYTES = 1024 * 1024
        private const val MAX_OPEN_BYTES = 8L * 1024 * 1024
        private const val MAX_ICON_CACHE_BYTES = 8 * 1024 * 1024
    }
}
