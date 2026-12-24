package org.kryptopass.android.vault

import java.util.UUID
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpErrorCode
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.vault.DeletedElsewhere
import org.kryptopass.vault.ItemEdit
import org.kryptopass.vault.FolderState
import org.kryptopass.vault.ItemIcon
import org.kryptopass.vault.ItemState
import org.kryptopass.vault.ItemRevision
import okio.ByteString
import org.kryptopass.vault.OpenedItem
import org.kryptopass.vault.Vault
import org.kryptopass.vault.VaultCipher
import org.kryptopass.vault.VaultException
import org.kryptopass.vault.VaultProjection
import org.kryptopass.vault.VaultStore
import org.kryptopass.vaultstore.AndroidVaultStore
import org.kryptopass.vaultstore.DesktopBackupSnapshot
import org.kryptopass.vaultstore.DesktopBackupImport
import org.kryptopass.vaultstore.BackupImportException
import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream

/** Sanitized error intended for the vault UI. */
class VaultFailureMessage(val safeMessage: String) : Exception("vault_operation_failed") {
    override fun toString(): String = "VaultFailureMessage([redacted])"
}

/** What the vault screen shows. */
data class LocalFolder(val id: String, val path: List<String>) {
    override fun toString() = "LocalFolder(<redacted>)"
}

class VaultEntries(entries: List<LocalVaultEntry>, val unreadableCount: Int, val folders: List<LocalFolder> = emptyList()) {
    val entries: List<LocalVaultEntry> = java.util.Collections.unmodifiableList(ArrayList(entries))

    override fun toString(): String = "VaultEntries(count=${entries.size}, unreadable=$unreadableCount)"
}

/** Public facts about one held key, used only to explain items that stay closed. */
class HeldKeyInfo(val fingerprint: String, val name: String)

/**
 * The application layer of the vault on this device: the phone's equivalent of Desktop's `kp-app`.
 * It joins the vault use cases (`vault-core`), the store (`vault-store`) and the keys, and needs
 * nothing from any other device. Calls block; callers run them off the main thread.
 */
class VaultRepository(
    private val store: VaultStore,
    private val identity: SyncIdentity,
    private val engine: OpenPgpEngine = OpenPgpEngine(),
) {
    @Volatile private var lastProjection: VaultProjection? = null

    /** Grows when this device or a Sync session stores an object. */
    fun changeCount(): Int = store.objectCount()

    /** A recovered vault uses the same local signer but its own store and no Sync binding. */
    fun isolated(recovered: VaultStore): VaultRepository = VaultRepository(recovered, identity, engine)

    /** A Desktop-format OpenPGP backup; its snapshot contains ciphertext and the full graph. */
    fun exportBackup(context: Context, certificate: ByteArray, fingerprint: String): ByteArray {
        val source = store as? AndroidVaultStore ?: throw VaultFailureMessage("La bóveda no admite copias en esta versión.")
        val plaintext = DesktopBackupSnapshot.create(context, source, fingerprint)
        return try { engine.encryptBackup(plaintext, listOf(OpenPgpRecipient(certificate, fingerprint))) }
        finally { plaintext.fill(0) }
    }

    fun restoreBackup(context: Context, uri: Uri, keys: List<UnlockedOpenPgpKey>, ensureActive: () -> Unit): String {
        val ciphertext = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (count > OpenPgpEngine.MAX_BACKUP_CIPHERTEXT_BYTES - output.size()) {
                    throw VaultFailureMessage("La copia supera el tamaño permitido.")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw VaultFailureMessage("No se pudo abrir la copia elegida.")
        try {
            var plaintext: ByteArray? = null
            for (key in keys) {
                ensureActive()
                try { plaintext = engine.decryptBackup(ciphertext, key); break }
                catch (_: OpenPgpException) { /* Another open key may be the recipient. */ }
            }
            val opened = plaintext ?: throw VaultFailureMessage("No se pudo descifrar la copia con las claves desbloqueadas en este teléfono.")
            return try { DesktopBackupImport.import(context, opened, ensureActive) }
            catch (failure: BackupImportException) { throw VaultFailureMessage(failure.safeMessage) }
            finally { opened.fill(0) }
        } finally { ciphertext.fill(0) }
    }

    private fun vault(keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>) =
        Vault(store, KeysCipher(engine, keys, certificates), identity)

    /** Opens every item the open keys read; the rest are listed as closed, with their reason. */
    fun listEntries(
        keys: List<UnlockedOpenPgpKey>,
        heldKeys: List<HeldKeyInfo> = emptyList(),
        ensureActive: () -> Unit = {},
    ): VaultEntries {
        val projection = vault(keys, emptyMap()).open(lastProjection, ensureActive)
        lastProjection = projection
        val open = keys.map { it.fingerprint }.toSet()
        val folders = projection.folders.associateBy { it.id }
        fun path(folder: UUID?): List<String> {
            val names = ArrayList<String>()
            var current = folder
            val seen = HashSet<UUID>()
            while (current != null && seen.add(current)) {
                val known = folders[current] ?: break
                names.add(0, known.state.name)
                current = known.state.parent
            }
            return names
        }
        val entries = ArrayList<LocalVaultEntry>(projection.items.size + projection.opaque.size)
        projection.items.mapTo(entries) { item ->
            ItemMapping.toEntry(item, path(item.state.folder), item.recipients.firstOrNull { it in open })
        }
        for (item in projection.opaque) {
            // Why an item cannot be opened comes from its recipients: "foreign" only when none
            // of its keys is held here. Held and open yet unopened is a fault, never foreign.
            val held = heldKeys.filter { it.fingerprint in item.recipients }
            val blocked = held.filter { it.fingerprint !in open }
            val failed = held.isNotEmpty() && blocked.isEmpty()
            if (failed) {
                android.util.Log.w("KryptoPassVault", "An item for an open key on this phone could not be opened")
            }
            val reason = when {
                blocked.isNotEmpty() -> LOCKED_REASON_PREFIX + " desbloquea la clave de " + blocked.joinToString(", ") { it.name }
                failed -> FAILED_REASON
                else -> FOREIGN_KEY_REASON
            }
            entries += LocalVaultEntry(
                id = item.id.toString(),
                revision = 0,
                title = when {
                    blocked.isNotEmpty() -> "Clave bloqueada"
                    failed -> "No se pudo abrir"
                    else -> "No legible en este dispositivo"
                },
                kind = LocalEntryKind.UNSUPPORTED,
                notes = reason,
                expectedSyncHeads = item.heads,
                contentSupported = false,
                hasConflict = item.heads.size > 1,
                unavailableReason = reason,
            )
        }
        val visibleFolders = projection.folders.map { LocalFolder(it.id.toString(), path(it.id)) }
        return VaultEntries(entries, projection.opaque.size, visibleFolders)
    }

    /** Creates an independently synced folder under a currently readable parent. */
    fun createFolder(name: String, parent: String?, keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>, defaultKey: String) = guarded {
        val clean = name.trim()
        if (clean.isEmpty() || clean.toByteArray(Charsets.UTF_8).size > 256 || clean.any { Character.isISOControl(it) }) {
            throw VaultFailureMessage("Escribe un nombre de carpeta válido de hasta 256 bytes.")
        }
        val vault = vault(keys, certificates)
        val parentId = parent?.let(UUID::fromString)
        if (parentId != null && vault.open(lastProjection).folders.none { it.id == parentId }) {
            throw VaultFailureMessage("La carpeta elegida ya no está disponible. Recarga y vuelve a intentarlo.")
        }
        vault.createFolder(FolderState(clean, parentId, FolderState.DEFAULT_ICON, FolderState.DEFAULT_COLOR, emptyList()), listOf(defaultKey))
    }

    /** Moves only the item state; the existing encrypted content and recipients are retained. */
    fun moveEntry(entry: LocalVaultEntry, destination: String?, keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>) = guarded {
        val vault = vault(keys, certificates)
        val projection = vault.open(lastProjection)
        val folderId = destination?.let(UUID::fromString)
        if (folderId != null && projection.folders.none { it.id == folderId }) {
            throw VaultFailureMessage("La carpeta elegida ya no está disponible. Recarga y vuelve a intentarlo.")
        }
        val item = projection.items.firstOrNull { it.id.toString() == entry.id } ?: throw VaultException(VaultException.Code.NOT_READABLE)
        vault.update(ItemEdit(id = item.id, expectedHeads = entry.expectedSyncHeads, folder = folderId, moveFolder = true))
    }

    fun history(entry: LocalVaultEntry, keys: List<UnlockedOpenPgpKey>): List<ItemRevision> =
        vault(keys, emptyMap()).history(UUID.fromString(entry.id))

    fun openRevision(entry: LocalVaultEntry, revision: ByteString, keys: List<UnlockedOpenPgpKey>): LocalVaultEntry {
        val opened = vault(keys, emptyMap()).openRevision(UUID.fromString(entry.id), revision)
        return ItemMapping.toEntry(opened, emptyList(), opened.recipients.firstOrNull { fp -> keys.any { it.fingerprint == fp } })
    }

    fun restoreRevision(entry: LocalVaultEntry, revision: ByteString, keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>) = guarded {
        vault(keys, certificates).restoreRevision(UUID.fromString(entry.id), entry.expectedSyncHeads, revision)
    }

    /** Items other devices deleted that the open keys can still restore, newest first. */
    fun deletedElsewhere(keys: List<UnlockedOpenPgpKey>): List<DeletedElsewhere> =
        vault(keys, emptyMap()).deletedElsewhere().sortedByDescending { it.deletedAtMillis }

    fun restoreDeleted(version: ByteString, keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>) = guarded {
        vault(keys, certificates).restoreDeleted(version)
    }

    fun forgetDeleted(version: ByteString) = store.forgetRecoverable(version)

    internal fun openConflict(entry: LocalVaultEntry, keys: List<UnlockedOpenPgpKey>, folders: List<LocalFolder>): ConflictReview {
        val vault = vault(keys, emptyMap())
        val conflict = vault.openConflict(UUID.fromString(entry.id), entry.expectedSyncHeads)
        requireConsistentSsh(conflict)
        return ConflictReview(conflict, folders)
    }

    internal fun resolveConflict(entry: LocalVaultEntry, choices: Map<String, Int>, keys: List<UnlockedOpenPgpKey>, certificates: Map<String, ByteArray>) = guarded {
        val vault = vault(keys, certificates)
        // Reopen the reviewed heads so a changed or unreadable side can never be silently merged.
        val conflict = vault.openConflict(UUID.fromString(entry.id), entry.expectedSyncHeads)
        requireConsistentSsh(conflict)
        val review = ConflictReview(conflict, emptyList())
        val (state, document) = review.combine(choices)
        vault.resolveConflict(UUID.fromString(entry.id), entry.expectedSyncHeads, state, TemplateRules.prepare(document))
    }

    private fun requireConsistentSsh(conflict: org.kryptopass.vault.ItemConflict) {
        val first = conflict.first.document
        val second = conflict.second.document
        if (first.template != "ssh-key" || first.values["private-key"] != second.values["private-key"]) return
        if (listOf("public-key", "fingerprint").any { first.values[it] != second.values[it] }) {
            throw VaultFailureMessage("La clave SSH derivada no coincide entre versiones. Resuelve el conflicto en Desktop.")
        }
    }

    /**
     * Writes [entry]: an edit of what it was opened from, or a new item for [defaultKey]. An edit
     * stays encrypted to all the item's recipients, so it needs each one's certificate.
     */
    fun save(
        entry: LocalVaultEntry,
        keys: List<UnlockedOpenPgpKey>,
        certificates: Map<String, ByteArray>,
        defaultKey: String,
    ) = guarded {
        val vault = vault(keys, certificates)
        val content = entry.content
            ?: throw VaultFailureMessage("Este contenido no se puede guardar en esta versión.")
        if (entry.expectedSyncHeads.isEmpty()) {
            val document = TemplateRules.prepare(ItemMapping.document(entry.kind, content, null))
            vault.create(
                ItemState(
                    title = entry.title,
                    folder = null,
                    favorite = entry.favorite,
                    trashed = entry.trashed,
                    template = (content as? EntryContent.Templated)?.template ?: ItemMapping.templateOf(entry.kind),
                    icon = chosenIcon(entry.icon),
                ),
                document,
                listOf(defaultKey),
            )
            return@guarded
        }
        val opened = vault.open(lastProjection).items.firstOrNull { it.id.toString() == entry.id }
            ?: throw VaultException(VaultException.Code.NOT_READABLE)
        val document = TemplateRules.prepare(ItemMapping.document(entry.kind, content, opened.document))
        vault.update(
            ItemEdit(
                id = opened.id,
                expectedHeads = entry.expectedSyncHeads,
                title = entry.title,
                favorite = entry.favorite,
                trashed = entry.trashed,
                changeIcon = entry.icon != ItemMapping.iconOf(opened.state.icon),
                icon = chosenIcon(entry.icon),
                document = document,
            ),
        )
    }

    /** Deletes an item for good on every device it reaches. */
    fun delete(entry: LocalVaultEntry, keys: List<UnlockedOpenPgpKey>) = guarded {
        vault(keys, emptyMap()).remove(UUID.fromString(entry.id), entry.expectedSyncHeads)
    }

    private fun chosenIcon(icon: VaultIcon?): ItemIcon? = when (icon) {
        is VaultIcon.Theme -> ItemIcon.Theme(icon.name)
        is VaultIcon.Image -> throw VaultFailureMessage(
            "Los iconos con imagen todavía no se pueden guardar. Elige un icono del tema o el automático.",
        )
        else -> null
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (failure: VaultException) {
            android.util.Log.w("KryptoPassVault", "Vault write refused code=${failure.code}")
            throw VaultFailureMessage(
                when (failure.code) {
                    VaultException.Code.STALE ->
                        "Este elemento cambió mientras lo editabas. Ábrelo de nuevo para no perder esos cambios."
                    VaultException.Code.CONFLICTED ->
                        "Este elemento se editó en dos dispositivos a la vez. Resuelve el conflicto antes de cambiarlo."
                    VaultException.Code.MISSING_CERTIFICATE ->
                        "Este elemento también está cifrado para una clave cuyo certificado no está en este teléfono."
                    VaultException.Code.NOT_READABLE ->
                        "Este elemento está cifrado para una clave que no está abierta en este teléfono."
                    VaultException.Code.CONFLICT_UNSUPPORTED ->
                        "Este conflicto tiene más de dos versiones, plantillas distintas o destinatarios diferentes. Resuélvelo en Desktop."
                    VaultException.Code.NOT_FOUND -> "Este elemento ya no existe."
                    else -> "No se pudo guardar el elemento."
                },
            )
        }
    }

    companion object {
        const val LOCKED_REASON_PREFIX = "Bloqueada:"
        const val MAYBE_LOCKED_REASON = "Puede que necesite desbloquear una clave."
        const val FOREIGN_KEY_REASON_TEXT = "Cifrado con una clave que este teléfono no tiene."
        private const val FOREIGN_KEY_REASON = FOREIGN_KEY_REASON_TEXT
        private const val FAILED_REASON =
            "Este elemento está cifrado para una clave de este teléfono, pero no se pudo abrir. Es un fallo y queda en el registro."
    }
}

/** Encrypts with the certificates held here and decrypts with whichever open key is a recipient. */
private class KeysCipher(
    private val engine: OpenPgpEngine,
    private val keys: List<UnlockedOpenPgpKey>,
    private val certificates: Map<String, ByteArray>,
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, recipients: List<String>): ByteArray {
        val wanted = recipients.map { fingerprint ->
            val certificate = certificates[fingerprint] ?: throw VaultException(VaultException.Code.MISSING_CERTIFICATE)
            OpenPgpRecipient(certificate, fingerprint)
        }
        return engine.encrypt(plaintext, wanted)
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray? {
        for (key in keys) {
            try {
                return engine.decrypt(ciphertext, key)
            } catch (failure: OpenPgpException) {
                if (failure.code != OpenPgpErrorCode.WRONG_RECIPIENT) throw failure
            }
        }
        return null
    }
}
