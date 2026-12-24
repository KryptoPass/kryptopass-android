package org.kryptopass.android.vault

import org.kryptopass.vault.DeletedElsewhere
import org.kryptopass.openpgp.OpenPgpErrorCode
import org.kryptopass.android.sync.StatementSigner
import org.kryptopass.android.sync.DeviceRevokedException
import org.kryptopass.android.sync.DeviceAuthority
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
import kotlinx.coroutines.NonCancellable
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
import org.kryptopass.vault.ItemRevision
import org.kryptopass.vault.VaultException
import org.kryptopass.vaultstore.AndroidVaultStore
import org.kryptopass.vaultstore.DesktopBackupImport
import okio.ByteString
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
    val folders: List<LocalFolder> = emptyList(),
    /** A restored vault is isolated from the primary vault's Sync binding. */
    val recoveredVaultId: String? = null,
) {
    override fun toString() = "LocalVaultSnapshot(<redacted>)"
}

typealias AuthenticateVault = suspend (BiometricPrompt.CryptoObject) -> Cipher?

/** Owns a foreground unlock session; optional remembered passphrases remain biometric-sealed. */
class LocalVaultController(context: Context) : AutoCloseable {
    private val context = context.applicationContext
    private val engine = OpenPgpEngine()
    private val keyRing = OpenPgpKeyRing(this.context)
    /** Remembered passphrases of the held keys; shared with the approval screen through the keyring. */
    val passphrases = KeyPassphrases(this.context)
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

    /** Keys opened by the last unlock; may omit identities whose passphrase differs. */
    private var unlockedKeys: List<UnlockedOpenPgpKey> = emptyList()
    private var openingKeys: List<UnlockedOpenPgpKey> = emptyList()
    private var stagedKey: ByteArray? = null
    private var vaultRepository: VaultRepository? = null
    private var primaryVaultRepository: VaultRepository? = null
    private var recoveredStore: AndroidVaultStore? = null
    private var activeRecoveryId: String? = null
    @Volatile private var loadedChangeCount = -1
    @Volatile private var closed = false
    /** Display copies of icon images; never written to disk. */
    private val iconCache = object : LruCache<String, Bitmap>(MAX_ICON_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    init {
        refresh()
        scope.launch(Dispatchers.IO) { runCatching { DesktopBackupImport.cleanStaging(context) } }
    }

    /** Whether this device's vault is ready. It needs no other device, only its own identity. */
    fun hasVault(): Boolean = synchronized(boundary) { vaultRepository != null }

    /** Public certificate of the primary identity, for the UI. */
    fun publicCertificate(): ByteArray? = synchronized(boundary) { identity?.publicCertificate }

    /** Binds this device's vault and shows it if keys are already open. */
    fun attachVault(repository: VaultRepository, onAttached: () -> Unit = {}) = operation { epoch ->
        val keys = synchronized(boundary) {
            primaryVaultRepository = repository
            vaultRepository = repository
            loadedChangeCount = -1
            unlockedKeys
        }
        if (keys.isNotEmpty()) {
            val projection = withContext(Dispatchers.IO) {
                ensureCurrent(epoch)
                loadEntries(keys, repository, epoch)
            }
            synchronized(boundary) {
                ensureCurrent(epoch)
                mutable.value = snapshot(
                    entries = projection.entries,
                    folders = projection.folders,
                    unsupportedEntryCount = projection.unsupportedEntryCount,
                    iconImages = projection.icons,
                )
            }
        }
        onAttached()
    }

    /** Rereads the open vault when Sync stored revisions since the last projection. */
    fun reloadIfChanged() {
        val selected = synchronized(boundary) {
            if (closed || mutable.value.busy || unlockedKeys.isEmpty()) return
            vaultRepository ?: return
        }
        scope.launch {
            val count = try { withContext(Dispatchers.IO) { selected.changeCount() } } catch (failure: Exception) {
                android.util.Log.w("KryptoPassVault", "Ledger revision count failed error=${failure.javaClass.simpleName}", failure)
                return@launch
            }
            if (count == loadedChangeCount) return@launch
            android.util.Log.i("KryptoPassVault", "Ledger changed; reloading vault loaded=$loadedChangeCount now=$count")
            operation { epoch ->
                if (synchronized(boundary) { vaultRepository !== selected }) return@operation
                val keys = synchronized(boundary) { unlockedKeys }.takeIf { it.isNotEmpty() } ?: return@operation
                val projection = withContext(Dispatchers.IO) {
                    ensureCurrent(epoch)
                    loadEntries(keys, selected, epoch)
                }
                synchronized(boundary) {
                    ensureCurrent(epoch)
                    if (vaultRepository !== selected) return@synchronized
                    mutable.value = snapshot(
                        entries = projection.entries,
                        folders = projection.folders,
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

    fun unlock(passphrase: CharArray, authenticate: AuthenticateVault, useRemembered: Boolean = false, remember: Boolean = false) = operation(passphrase) { epoch ->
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
                keys = withContext(Dispatchers.Default) { openAll(blocks, passphrase, useRemembered) }
                if (remember && !useRemembered) rememberOpened(blocks, keys.map { it.fingerprint }, passphrase, authenticate, epoch)
            } finally { blocks.wipeAll(); passphrase.fill('\u0000') }
            logPhase("openpgp_key")
            val selected = synchronized(boundary) {
                ensureCurrent(epoch)
                openingKeys = keys
                vaultRepository
            }
            val projection = withContext(Dispatchers.IO) { loadEntries(keys, selected, epoch) }
            logPhase("entries")
            synchronized(boundary) {
                ensureCurrent(epoch)
                unlockedKeys.forEach { it.close() }
                unlockedKeys = keys
                transferred = true
                mutable.value = snapshot(
                    unlocked = true,
                    entries = projection.entries,
                    folders = projection.folders,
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

    /** Remembering is optional: when it fails the keys just opened stay open and nothing is saved. */
    private suspend fun rememberOpened(
        blocks: List<ProtectedKeyBlock>, fingerprints: List<String>, passphrase: CharArray,
        authenticate: AuthenticateVault, epoch: Long,
    ) {
        try {
            passphrases.rememberFromBlocks(blocks, fingerprints, passphrase, true, authenticate,
                stillAllowed = { epoch == generation && !closed })
        } catch (failure: KeyPassphraseFailure) {
            android.util.Log.w("KryptoPassVault", "Unlock: passphrase not remembered reason=${failure.reason} keys=${fingerprints.size}")
        }
    }

    /**
     * Opens every block with the one entered passphrase. A key that does not open with it stays
     * locked (its records show as unavailable); the unlock fails only when no key opens.
     */
    private fun openAll(blocks: List<ProtectedKeyBlock>, passphrase: CharArray, useRemembered: Boolean = false): List<UnlockedOpenPgpKey> {
        val opened = ArrayList<UnlockedOpenPgpKey>(blocks.size)
        var firstFailure: OpenPgpException? = null
        try {
            for (block in blocks) {
                if (useRemembered && block.remembered?.useForVault != true) continue
                val chars = if (useRemembered) org.kryptopass.android.vault.storage.PassphraseEncoding.chars(checkNotNull(block.remembered).bytes) else passphrase
                try {
                    opened += engine.unlockPrivateKey(block.bytes, chars, block.fingerprint)
                } catch (failure: OpenPgpException) {
                    android.util.Log.w("KryptoPassVault", "Identity not opened code=${failure.code}")
                    if (firstFailure == null) firstFailure = failure
                } finally { if (useRemembered) chars.fill('\u0000') }
            }
        } catch (failure: Throwable) {
            opened.forEach { it.close() }
            throw failure
        }
        if (opened.isEmpty()) throw firstFailure ?: VaultFailure(if (useRemembered) "No hay una contraseña guardada habilitada para la bóveda. Escríbela o configúrala en Claves." else "No se pudo abrir ninguna clave.")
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
        val target = defaultIdentity ?: stored
        if (!entry.isEditable) {
            throw VaultFailure(when {
                entry.hasConflict -> "Este elemento se editó en dos dispositivos a la vez. Resuelve el conflicto antes de cambiarlo."
                !entry.contentSupported || entry.kind == LocalEntryKind.UNSUPPORTED ->
                    entry.unavailableReason ?: "Este elemento no se puede editar en este teléfono."
                else -> "Este elemento no se puede editar en su estado actual."
            })
        }
        val selected = synchronized(boundary) { vaultRepository }
            ?: throw VaultFailure("La bóveda de este dispositivo aún no está lista. Inténtalo de nuevo.")
        val projection = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            val certificates = identities.associate { it.fingerprint to it.publicCertificate }
            try {
                selected.save(entry, keys, certificates, target.fingerprint)
            } finally {
                certificates.values.forEach { it.fill(0) }
            }
            iconPng?.fill(0)
            loadEntries(keys, selected, epoch)
        }
        synchronized(boundary) {
            ensureCurrent(epoch)
            mutable.value = snapshot(
                entries = projection.entries,
                folders = projection.folders,
                unsupportedEntryCount = projection.unsupportedEntryCount,
                iconImages = projection.icons,
            )
        }
        onSaved()
    }

    fun createFolder(name: String, parent: String?, onSaved: () -> Unit = {}) = folderOperation(onSaved) { repository, keys, certificates, defaultKey ->
        repository.createFolder(name, parent, keys, certificates, defaultKey)
    }

    fun exportBackup(destination: Uri, onSaved: () -> Unit = {}) = operation { epoch ->
        if (unlockedKeys.isEmpty()) throw VaultFailure("Desbloquea la bóveda para crear la copia.")
        val target = defaultIdentity ?: throw VaultFailure("Importa primero tu clave.")
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            val certificate = target.publicCertificate
            try {
                val encrypted = selected.exportBackup(context, certificate, target.fingerprint)
                try {
                    ensureCurrent(epoch)
                    val output = context.contentResolver.openOutputStream(destination, "wt")
                        ?: throw VaultFailure("No se pudo abrir el archivo elegido.")
                    output.use { it.write(encrypted); it.flush() }
                } finally { encrypted.fill(0) }
            } finally { certificate.fill(0) }
        }
        ensureCurrent(epoch)
        onSaved()
    }

    /** Validates into a new independent store. The active vault is never overwritten or merged. */
    fun restoreBackup(source: Uri, onRestored: (String) -> Unit = {}) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la clave de la copia.")
        val selected = synchronized(boundary) { primaryVaultRepository }
            ?: throw VaultFailure("La bóveda principal no está lista.")
        val id = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            selected.restoreBackup(context, source, keys) { ensureCurrent(epoch) }
        }
        ensureCurrent(epoch)
        onRestored(id)
    }

    fun listRecovered(onLoaded: (List<Pair<String, Long>>) -> Unit) {
        if (closed) return
        val epoch = generation
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { AndroidVaultStore.recovered(context) }
                ensureCurrent(epoch)
                onLoaded(list)
            } catch (_: CancellationException) { } catch (_: Exception) { onLoaded(emptyList()) }
        }
    }

    /** Opens an isolated store for local use; the Sync owner keeps the primary store. */
    fun openRecovered(id: String, onOpened: () -> Unit = {}) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val primary = synchronized(boundary) { primaryVaultRepository } ?: throw VaultFailure("La bóveda principal no está lista.")
        var replacement: AndroidVaultStore? = null
        var installed = false
        try {
            val pair = withContext(Dispatchers.IO) {
                ensureCurrent(epoch)
                val store = AndroidVaultStore.openRecovered(context, id)
                replacement = store
                val repository = primary.isolated(store)
                repository to loadEntries(keys, repository, epoch)
            }
            val previous = synchronized(boundary) {
                ensureCurrent(epoch)
                val old = recoveredStore
                recoveredStore = replacement
                vaultRepository = pair.first
                activeRecoveryId = id
                installed = true
                mutable.value = snapshot(entries = pair.second.entries, folders = pair.second.folders,
                    unsupportedEntryCount = pair.second.unsupportedEntryCount, iconImages = pair.second.icons)
                old
            }
            withContext(Dispatchers.IO) { previous?.close() }
            onOpened()
        } finally {
            if (!installed) withContext(NonCancellable + Dispatchers.IO) { replacement?.close() }
        }
    }

    fun openPrimary(onOpened: () -> Unit = {}) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val primary = synchronized(boundary) { primaryVaultRepository } ?: throw VaultFailure("La bóveda principal no está lista.")
        val projection = withContext(Dispatchers.IO) { ensureCurrent(epoch); loadEntries(keys, primary, epoch) }
        val previous = synchronized(boundary) {
            ensureCurrent(epoch)
            val old = recoveredStore
            recoveredStore = null
            vaultRepository = primary
            activeRecoveryId = null
            mutable.value = snapshot(entries = projection.entries, folders = projection.folders,
                unsupportedEntryCount = projection.unsupportedEntryCount, iconImages = projection.icons)
            old
        }
        withContext(Dispatchers.IO) { previous?.close() }
        onOpened()
    }

    fun moveEntry(entry: LocalVaultEntry, destination: String?, onSaved: () -> Unit = {}) = folderOperation(onSaved) { repository, keys, certificates, _ ->
        if (!entry.isEditable) throw VaultFailure("Este elemento no se puede mover en su estado actual.")
        repository.moveEntry(entry, destination, keys, certificates)
    }

    fun loadHistory(entry: LocalVaultEntry, onLoaded: (List<ItemRevision>) -> Unit) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        val history = withContext(Dispatchers.IO) { ensureCurrent(epoch); selected.history(entry, keys) }
        ensureCurrent(epoch)
        onLoaded(history)
    }

    fun openRevision(entry: LocalVaultEntry, revision: ByteString, onOpened: (LocalVaultEntry) -> Unit) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        val version = withContext(Dispatchers.IO) { ensureCurrent(epoch); selected.openRevision(entry, revision, keys) }
        ensureCurrent(epoch)
        onOpened(version)
    }

    fun restoreRevision(entry: LocalVaultEntry, revision: ByteString, onSaved: () -> Unit = {}) = folderOperation(onSaved) { repository, keys, certificates, _ ->
        if (!entry.isEditable) throw VaultFailure("Resuelve el conflicto antes de restaurar una versión.")
        repository.restoreRevision(entry, revision, keys, certificates)
    }

    fun loadDeletedElsewhere(onLoaded: (List<DeletedElsewhere>) -> Unit) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        val deleted = withContext(Dispatchers.IO) { ensureCurrent(epoch); selected.deletedElsewhere(keys) }
        ensureCurrent(epoch)
        onLoaded(deleted)
    }

    fun restoreDeleted(version: ByteString, onSaved: () -> Unit) = folderOperation(onSaved) { repository, keys, certificates, _ ->
        repository.restoreDeleted(version, keys, certificates)
    }

    fun forgetDeleted(version: ByteString, onDone: () -> Unit) = operation { epoch ->
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        withContext(Dispatchers.IO) { ensureCurrent(epoch); selected.forgetDeleted(version) }
        onDone()
    }

    /** Authorizes this phone with each of [fingerprints] the passphrase opens; at least one must open. */
    fun certifyDevice(
        fingerprints: List<String>, passphrase: CharArray, authenticate: AuthenticateVault,
        authority: DeviceAuthority, onDone: () -> Unit,
    ) = operation(passphrase) { epoch ->
        if (signStatements(fingerprints, passphrase, authenticate, epoch, authority::certify) == 0) {
            throw VaultFailure("La contraseña no abre ninguna de estas claves.")
        }
        onDone()
    }

    /**
     * Revokes [device] with every held key that certifies it. When their passphrases differ, each call
     * revokes with those that open and asks for the rest.
     */
    fun revokeDevice(
        device: ByteString, passphrase: CharArray, authenticate: AuthenticateVault,
        authority: DeviceAuthority, onDone: () -> Unit,
    ) = operation(passphrase) { epoch ->
        val keys = withContext(Dispatchers.IO) { authority.certifying(device) }
        val signed = signStatements(keys, passphrase, authenticate, epoch) { key, sign -> authority.revoke(device, key, sign) }
        if (keys.isNotEmpty() && signed == 0) throw VaultFailure("La contraseña de la clave no es correcta.")
        val left = withContext(Dispatchers.IO) { authority.certifying(device) }
        if (left.isNotEmpty()) {
            throw VaultFailure("Falta revocarlo con otra clave: " + left.joinToString(", ") { "…" + it.takeLast(16) })
        }
        onDone()
    }

    /** Runs [act] with a signer for each of [fingerprints] that [passphrase] opens; returns how many. */
    private suspend fun signStatements(
        fingerprints: List<String>, passphrase: CharArray, authenticate: AuthenticateVault, epoch: Long,
        act: (String, StatementSigner) -> Unit,
    ): Int {
        if (fingerprints.isEmpty()) return 0
        val blocks = readProtectedKeyBlocks(authenticate, epoch)
        try {
            return withContext(Dispatchers.IO) {
                blocks.filter { it.fingerprint in fingerprints }.count { block ->
                    ensureCurrent(epoch)
                    try {
                        act(block.fingerprint) { engine.signStatement(block.bytes, passphrase, block.fingerprint, it) }
                        true
                    } catch (failure: OpenPgpException) {
                        if (failure.code != OpenPgpErrorCode.WRONG_PASSPHRASE) throw failure
                        false
                    }
                }
            }
        } finally { blocks.wipeAll() }
    }

    internal fun loadConflict(entry: LocalVaultEntry, onLoaded: (ConflictReview) -> Unit) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda.")
        val selected = synchronized(boundary) { vaultRepository } ?: throw VaultFailure("La bóveda no está lista.")
        val folders = mutable.value.folders
        val review = withContext(Dispatchers.IO) { ensureCurrent(epoch); selected.openConflict(entry, keys, folders) }
        ensureCurrent(epoch)
        onLoaded(review)
    }

    internal fun resolveConflict(entry: LocalVaultEntry, choices: Map<String, Int>, onSaved: () -> Unit = {}) = folderOperation(onSaved) { repository, keys, certificates, _ ->
        if (!entry.hasConflict || !entry.contentSupported) throw VaultFailure("Este conflicto ya no se puede resolver aquí.")
        repository.resolveConflict(entry, choices, keys, certificates)
    }

    private fun folderOperation(
        onSaved: () -> Unit,
        change: (VaultRepository, List<UnlockedOpenPgpKey>, Map<String, ByteArray>, String) -> Unit,
    ) = operation { epoch ->
        val keys = unlockedKeys.takeIf { it.isNotEmpty() } ?: throw VaultFailure("Desbloquea la bóveda para guardar.")
        val target = defaultIdentity ?: throw VaultFailure("Importa primero tu clave.")
        val selected = synchronized(boundary) { vaultRepository }
            ?: throw VaultFailure("La bóveda de este dispositivo aún no está lista.")
        val projection = withContext(Dispatchers.IO) {
            ensureCurrent(epoch)
            val certificates = identities.associate { it.fingerprint to it.publicCertificate }
            try { change(selected, keys, certificates, target.fingerprint) }
            finally { certificates.values.forEach { it.fill(0) } }
            loadEntries(keys, selected, epoch)
        }
        synchronized(boundary) {
            ensureCurrent(epoch)
            mutable.value = snapshot(entries = projection.entries, folders = projection.folders,
                unsupportedEntryCount = projection.unsupportedEntryCount, iconImages = projection.icons)
        }
        onSaved()
    }

    /**
     * Opens one identity with its own passphrase, e.g. a key whose passphrase differs from the one
     * used for the rest. Other open keys stay open; a wrong passphrase leaves this one locked.
     */
    fun unlockKey(fingerprint: String, passphrase: CharArray, authenticate: AuthenticateVault, useRemembered: Boolean = false, remember: Boolean = false) =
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
                    val chars = if (useRemembered) {
                        val saved = block.remembered?.takeIf { it.useForVault }
                            ?: throw VaultFailure("Activa el uso para la bóveda en Contraseña y huella, o escríbela.")
                        org.kryptopass.android.vault.storage.PassphraseEncoding.chars(saved.bytes)
                    } else passphrase
                    try { key = withContext(Dispatchers.Default) { engine.unlockPrivateKey(block.bytes, chars, fingerprint) } }
                    finally { if (useRemembered) chars.fill('\u0000') }
                    if (remember && !useRemembered) rememberOpened(blocks, listOf(fingerprint), passphrase, authenticate, epoch)
                } finally { blocks.wipeAll(); passphrase.fill('\u0000') }
                val opened = checkNotNull(key)
                val keys = synchronized(boundary) {
                    ensureCurrent(epoch)
                    openingKeys = listOf(opened)
                    unlockedKeys + opened
                }
                val selected = synchronized(boundary) { vaultRepository }
                val projection = withContext(Dispatchers.IO) { loadEntries(keys, selected, epoch) }
                synchronized(boundary) {
                    ensureCurrent(epoch)
                    unlockedKeys = keys
                    transferred = true
                    mutable.value = snapshot(
                            unlocked = true,
                            entries = projection.entries,
                            folders = projection.folders,
                            unsupportedEntryCount = projection.unsupportedEntryCount,
                            iconImages = projection.icons,
                    )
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
        passphrases.clearHint(fingerprint)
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
        synchronized(boundary) { closed = true; recoveredStore?.close(); recoveredStore = null }
        scope.cancel()
    }

    private data class VaultProjection(
        val entries: List<LocalVaultEntry>,
        val unsupportedEntryCount: Int,
        val icons: Map<String, Bitmap> = emptyMap(),
        val folders: List<LocalFolder> = emptyList(),
    )

    /** Names of every held identity (public data), for precise "why closed" reasons. */
    private fun heldKeyInfos(): List<HeldKeyInfo> = identities.map { stored ->
        val name = mutable.value.keys.firstOrNull { it.fingerprint == stored.fingerprint }
            ?.userIds?.firstOrNull()?.substringBefore('<')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "…" + stored.fingerprint.takeLast(8)
        HeldKeyInfo(stored.fingerprint, name)
    }

    private fun loadEntries(
        keys: List<UnlockedOpenPgpKey>,
        selected: VaultRepository?,
        epoch: Long,
    ): VaultProjection {
        ensureCurrent(epoch)
        if (selected == null) return VaultProjection(emptyList(), 0)
        SyncActivity.reloadStarted()
        return try {
            loadedChangeCount = selected.changeCount()
            val estimate = mutable.value.entries.size.takeIf { it > 0 } ?: loadedChangeCount
            var checks = 0
            val projection = selected.listEntries(keys, heldKeyInfos()) {
                ensureCurrent(epoch)
                checks++
                if (checks % 50 == 0) SyncActivity.reloadProgress(checks, estimate)
            }
            SyncActivity.reloadFinished(projection.entries.size)
            VaultProjection(projection.entries, projection.unreadableCount, folders = projection.folders)
        } catch (failure: Exception) {
            SyncActivity.reloadFinished(mutable.value.entries.size)
            throw failure
        }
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
        folders: List<LocalFolder> = mutable.value.folders,
        recoveredVaultId: String? = activeRecoveryId,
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
        folders,
        recoveredVaultId,
    )

    private fun ensureCurrent(epoch: Long) {
        if (epoch != generation || closed) throw CancellationException("vault_session_ended")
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
                passphrases.clearHint(stored.fingerprint)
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
        is KeyPassphraseFailure -> failure.message ?: "No se pudo usar la contraseña guardada."
        is VaultFailureMessage -> failure.safeMessage
        is DeviceRevokedException -> "Esta clave revocó el acceso de este teléfono."
        is VaultException -> when (failure.code) {
            VaultException.Code.STALE -> "El elemento cambió. Ábrelo de nuevo para revisar sus versiones actuales."
            VaultException.Code.NOT_READABLE -> "No se pudo abrir una versión con las claves desbloqueadas en este teléfono."
            VaultException.Code.CONFLICT_UNSUPPORTED -> "Este conflicto tiene más de dos versiones, plantillas distintas o destinatarios diferentes. Resuélvelo en Desktop."
            else -> "No se pudo abrir o guardar la versión."
        }
        is SyncException -> when (failure.code) {
            SyncError.COLLISION -> "Este elemento cambió en otro dispositivo. Recarga y vuelve a intentarlo."
            SyncError.INVALID_SIGNATURE -> "La revisión no pertenece a un dispositivo autorizado."
            SyncError.INVALID_STORE -> "La bóveda Sync configurada no corresponde a esta clave."
            SyncError.LIMIT_EXCEEDED -> "La bóveda supera un límite de esta versión."
            else -> "No se pudo verificar o guardar una revisión Sync."
        }
        is OpenPgpException -> when (failure.code.name) {
            "WRONG_PASSPHRASE" -> "La contraseña de la clave no es correcta."
            "SIGNING_NOT_SUPPORTED" -> "Esta clave no puede firmar."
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
