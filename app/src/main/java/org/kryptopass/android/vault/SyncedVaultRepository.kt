package org.kryptopass.android.vault

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.vault.storage.VaultCiphertextRepository
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpErrorCode
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.sync.Operation
import org.kryptopass.sync.Revision
import org.kryptopass.sync.RevisionCodec
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID

/** Sanitized error intended for the vault UI. */
class SyncedVaultFailure(val safeMessage: String) : Exception("synced_vault_operation_failed") {
    override fun toString(): String = "SyncedVaultFailure([redacted])"
}

/** Current visible heads. Every conflicting branch is retained as a separate entry. */
class SyncedVaultProjection internal constructor(
    entries: List<LocalVaultEntry>,
    val unsupportedContentCount: Int,
) {
    val entries: List<LocalVaultEntry> = java.util.Collections.unmodifiableList(ArrayList(entries))

    override fun toString(): String =
        "SyncedVaultProjection(entryCount=${entries.size}, unsupportedContentCount=$unsupportedContentCount)"
}

/** Public facts about one held identity, used only to explain unreadable records. */
class HeldKeyInfo(val fingerprint: String, val name: String, val keyIds: Set<Long>)

data class LegacyVaultMigrationResult(val migratedRecordCount: Int)

/**
 * Explicit adapter from the signed Sync ledger to the Android vault projection.
 * The ledger is the only read/write authority while this adapter is bound.
 * Ledger, trust, signer and unlocked OpenPGP key are borrowed; none are retained here.
 */
class SyncedVaultRepository(
    private val ledger: SyncLedger,
    private val localIdentity: SyncIdentity,
    private val trust: TrustSource,
    localDeviceId: ByteString,
    localVaultId: ByteString,
    val openPgpFingerprint: String,
    private val engine: OpenPgpEngine = OpenPgpEngine(),
    /** True for a ledger whose ID was derived from [openPgpFingerprint]; false for an opaque ID. */
    val legacyBinding: Boolean = true,
) {
    val localDeviceId: ByteString = localDeviceId
    val localVaultId: ByteString = localVaultId

    init {
        if (ledger.vaultId != localVaultId) throw SyncException(SyncError.VAULT_MISMATCH)
        val identity = localIdentity.publicIdentity
        if (identity.deviceId != localDeviceId || trust.lookup(localDeviceId) != identity) {
            throw SyncException(SyncError.INVALID_SIGNATURE)
        }
        if (!openPgpFingerprint.matches(Regex("(?:[0-9A-F]{40}|[0-9A-F]{64})"))) {
            throw IllegalArgumentException("invalid_openpgp_fingerprint")
        }
    }

    /** Whether this ledger has ever accepted a revision; used to prevent stale-backend fallback. */
    fun hasRevisions(): Boolean = ledger.revisionCount() > 0

    /** Count of stored revisions; changes when Sync stores a remote revision or a local save. */
    fun revisionCount(): Int = ledger.revisionCount()

    /** Single-key convenience for callers that hold only one unlocked identity. */
    fun listEntries(
        unlockedKey: UnlockedOpenPgpKey,
        previous: List<LocalVaultEntry> = emptyList(),
        ensureActive: () -> Unit = {},
    ): SyncedVaultProjection = listEntries(listOf(unlockedKey), previous, ensureActive = ensureActive)

    /** Single-key convenience for [readAsset]. */
    fun readAsset(sha256: String, unlockedKey: UnlockedOpenPgpKey): ByteArray? =
        readAsset(sha256, listOf(unlockedKey))

    /**
     * Loads every current head, including conflicts and signed tombstones. Each record is opened
     * with whichever of [unlockedKeys] can read it; a record no held key opens, or that cannot be
     * read, becomes a read-only placeholder counted as unsupported instead of failing the vault.
     */
    fun listEntries(
        unlockedKeys: List<UnlockedOpenPgpKey>,
        previous: List<LocalVaultEntry> = emptyList(),
        /** Every held identity, locked or not, to explain why a record stays closed. */
        heldKeys: List<HeldKeyInfo> = emptyList(),
        ensureActive: () -> Unit = {},
    ): SyncedVaultProjection {
        val lockedKeys = heldKeys.filter { held -> unlockedKeys.none { it.fingerprint == held.fingerprint } }
        ensureActive()
        val heads = ledger.manifest()
        val headsByRecord = heads.groupBy { it.recordId }
        val entries = ArrayList<LocalVaultEntry>(heads.size)
        var totalPlaintextBytes = 0L
        var unsupportedCount = 0
        // Revisions are immutable, so an entry projected from the same single head is still
        // exact; only new or changed records are decrypted again. Conflicts always re-read.
        val heldFingerprints = unlockedKeys.map { it.fingerprint }.toSet() +
            (if (legacyBinding) setOf(openPgpFingerprint) else emptySet())
        val reusable = previous
            .filter { it.expectedSyncHeads.size == 1 && it.unavailableReason == null }
            .associateBy { it.expectedSyncHeads.single() }
        var reused = 0

        for (head in heads) {
            ensureActive()
            // Icon assets are separate records, read by hash only when an icon is shown.
            if (VaultIconAssets.isAssetRecordId(head.recordId)) continue
            val revision = ledger.get(head.revisionId)
                ?: throw SyncException(SyncError.INVALID_LEDGER)
            if (revision.recordId != head.recordId || revision.objectHash() != head.revisionHash) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            val allHeadIds = headsByRecord.getValue(head.recordId)
                .map { it.revisionId }
                .sortedWith(BYTE_STRING_COMPARATOR)
            val hasConflict = allHeadIds.size > 1
            val recordId = uuidFromBytes(head.recordId)
            if (!hasConflict) {
                reusable[head.revisionId]?.takeIf { it.id == recordId }?.let { known ->
                    if (!known.contentSupported || known.kind == LocalEntryKind.UNSUPPORTED ||
                        known.icon is VaultIcon.Unsupported
                    ) unsupportedCount++
                    entries += known
                    reused++
                    continue
                }
            }

            if (revision.operation == Operation.DELETE) {
                entries += LocalVaultEntry(
                    id = recordId,
                    revision = 0,
                    title = "Eliminado",
                    kind = LocalEntryKind.UNSUPPORTED,
                    expectedSyncHeads = allHeadIds,
                    contentSupported = false,
                    hasConflict = hasConflict,
                    isTombstone = true,
                )
                continue
            }

            val ciphertext = revision.ciphertext.toByteArray()
            // Public recipient key IDs, read before decrypting; only needed to explain a closed record.
            val recipients = if (lockedKeys.isNotEmpty()) engine.messageRecipientKeyIds(ciphertext) else null
            val plaintext = try {
                decryptWithAny(ciphertext, unlockedKeys)
            } catch (failure: OpenPgpException) {
                if (failure.code == OpenPgpErrorCode.KEY_CLOSED) throw failure
                android.util.Log.w("KryptoPassVault", "Record unreadable code=${failure.code}")
                entries += placeholder(recordId, allHeadIds, UNREADABLE_TITLE, UNREADABLE_REASON)
                unsupportedCount++
                continue
            } finally {
                ciphertext.fill(0)
            }
            if (plaintext == null) {
                val blocked = if (recipients != null) lockedKeys.filter { held -> held.keyIds.any { it in recipients } }
                    else emptyList()
                entries += when {
                    blocked.isNotEmpty() -> placeholder(
                        recordId, allHeadIds, LOCKED_KEY_TITLE,
                        LOCKED_REASON_PREFIX + " desbloquea la clave de " + blocked.joinToString(", ") { it.name } + ".",
                    )
                    // Recipients unknown but a held key is still locked: do not claim the key is missing.
                    recipients == null && lockedKeys.isNotEmpty() ->
                        placeholder(recordId, allHeadIds, LOCKED_KEY_TITLE, MAYBE_LOCKED_REASON)
                    else -> placeholder(recordId, allHeadIds, FOREIGN_KEY_TITLE, FOREIGN_KEY_REASON)
                }
                unsupportedCount++
                continue
            }
            try {
                ensureActive()
                totalPlaintextBytes += plaintext.size
                if (totalPlaintextBytes > MAX_OPEN_PLAINTEXT_BYTES) {
                    throw SyncedVaultFailure("La bóveda supera el límite de memoria de esta versión.")
                }
                val entry = try {
                    LocalVaultEntryCodec.decodeForSync(
                        plaintext,
                        recordId,
                        revision = 0,
                        fingerprints = heldFingerprints,
                        expectedSyncHeads = allHeadIds,
                    )
                } catch (_: IllegalArgumentException) {
                    entries += placeholder(recordId, allHeadIds, UNREADABLE_TITLE, UNREADABLE_REASON)
                    unsupportedCount++
                    continue
                }
                if (!entry.contentSupported || entry.kind == LocalEntryKind.UNSUPPORTED ||
                    entry.icon is VaultIcon.Unsupported
                ) unsupportedCount++
                entries += entry
            } finally {
                plaintext.fill(0)
            }
        }
        android.util.Log.i("KryptoPassVault", "Vault projection entries=${entries.size} reused=$reused decrypted=${entries.size - reused}")
        return SyncedVaultProjection(entries, unsupportedCount)
    }

    /**
     * Tries each key in order and returns the plaintext of the first that is a recipient, or null
     * when none is. Other failures (integrity, malformed) propagate: they are not a key mismatch.
     */
    private fun decryptWithAny(ciphertext: ByteArray, keys: List<UnlockedOpenPgpKey>): ByteArray? {
        for (key in keys) {
            try {
                return engine.decrypt(ciphertext, key)
            } catch (failure: OpenPgpException) {
                if (failure.code != OpenPgpErrorCode.WRONG_RECIPIENT) throw failure
            }
        }
        return null
    }

    private fun placeholder(recordId: String, heads: List<ByteString>, title: String, reason: String) = LocalVaultEntry(
        id = recordId,
        revision = 0,
        title = title,
        kind = LocalEntryKind.UNSUPPORTED,
        notes = reason,
        expectedSyncHeads = heads,
        contentSupported = false,
        hasConflict = heads.size > 1,
        unavailableReason = reason,
    )

    /**
     * Encrypts the current wrapper and appends it only if its exact head token still matches. The
     * object is sealed to [keyFingerprint] (default: the primary identity) with its certificate
     * [openPgpCertificate]; Desktop preserves the object's other recipients.
     */
    fun save(
        entry: LocalVaultEntry,
        unlockedKey: UnlockedOpenPgpKey,
        openPgpCertificate: ByteArray,
        keyFingerprint: String = openPgpFingerprint,
    ): Revision {
        if (!entry.isEditable) {
            throw SyncedVaultFailure(readOnlyReason(entry))
        }
        if (entry.expectedSyncHeads.isEmpty() && entry.revision > 0) {
            throw SyncedVaultFailure("Los datos locales requieren la migración explícita antes de guardarse en Sync.")
        }
        val recordId = uuidBytes(entry.id)
        val currentHeads = ledger.heads(recordId).map { it.revisionId }.sortedWith(BYTE_STRING_COMPARATOR)
        if (currentHeads.size > 1) {
            throw SyncedVaultFailure("Hay varias ramas para esta credencial. No se editará hasta resolver el conflicto.")
        }
        if (currentHeads != entry.expectedSyncHeads.sortedWith(BYTE_STRING_COMPARATOR)) {
            throw SyncException(SyncError.HEAD_CONFLICT)
        }

        val plaintext = LocalVaultEntryCodec.encode(entry, keyFingerprint)
        val certificate = openPgpCertificate.copyOf()
        val ciphertext = try {
            engine.encrypt(plaintext, certificate, keyFingerprint)
        } finally {
            plaintext.fill(0)
            certificate.fill(0)
        }
        try {
            if (ciphertext.isEmpty() || ciphertext.size > MAX_SYNC_CIPHERTEXT_BYTES) {
                throw SyncedVaultFailure("El contenido supera el límite de sincronización.")
            }
            return ledger.appendLocal(
                identity = localIdentity,
                recordId = recordId,
                expectedHeads = entry.expectedSyncHeads,
                operation = Operation.WRITE,
                ciphertext = ciphertext.toByteString(),
            )
        } finally {
            ciphertext.fill(0)
        }
    }

    /**
     * Reads the icon image with this hash, fully validated; null while the ledger holds no copy.
     * A copy that fails to decrypt or validate is skipped and logged without content.
     */
    fun readAsset(sha256: String, unlockedKeys: List<UnlockedOpenPgpKey>): ByteArray? {
        val recordId = VaultIconAssets.assetRecordId(localVaultId, sha256)
        for (head in ledger.heads(recordId)) {
            val revision = ledger.get(head.revisionId) ?: continue
            if (revision.operation != Operation.WRITE) continue
            val ciphertext = revision.ciphertext.toByteArray()
            try {
                val plaintext = decryptWithAny(ciphertext, unlockedKeys) ?: continue
                try {
                    return VaultIconAssets.decode(plaintext, sha256)
                } finally {
                    plaintext.fill(0)
                }
            } catch (failure: Exception) {
                android.util.Log.w(
                    "KryptoPassIcons",
                    "Icon asset rejected stage=read reason=${failure.message ?: failure.javaClass.simpleName}",
                )
            } finally {
                ciphertext.fill(0)
            }
        }
        return null
    }

    /**
     * Publishes one normalized PNG as an immutable asset record before the object that references
     * it. Returns false when the ledger already holds it (deduplicated by hash). A tombstoned
     * asset is written again over its tombstone, which is safe because the content is immutable.
     */
    fun writeAsset(png: ByteArray, openPgpCertificate: ByteArray, keyFingerprint: String = openPgpFingerprint): Boolean {
        val sha256 = VaultIconAssets.sha256Hex(png)
        val recordId = VaultIconAssets.assetRecordId(localVaultId, sha256)
        val heads = ledger.heads(recordId)
        if (heads.any { ledger.get(it.revisionId)?.operation == Operation.WRITE }) {
            android.util.Log.i("KryptoPassIcons", "Icon asset already in the ledger; not uploaded")
            return false
        }
        var count = 0
        var bytes = 0L
        for (head in ledger.manifest()) {
            if (!VaultIconAssets.isAssetRecordId(head.recordId)) continue
            val revision = ledger.get(head.revisionId) ?: continue
            if (revision.operation == Operation.WRITE) {
                count++
                bytes += revision.ciphertext.size
            }
        }
        val plaintext = VaultIconAssets.encode(png)
        val certificate = openPgpCertificate.copyOf()
        val ciphertext = try {
            engine.encrypt(plaintext, certificate, keyFingerprint)
        } finally {
            plaintext.fill(0)
            certificate.fill(0)
        }
        try {
            if (ciphertext.isEmpty() || ciphertext.size > MAX_SYNC_CIPHERTEXT_BYTES) {
                throw SyncedVaultFailure("La imagen supera el límite de sincronización.")
            }
            if (count >= VaultIconAssets.MAX_LEDGER_ASSETS ||
                bytes + ciphertext.size > VaultIconAssets.MAX_LEDGER_ASSET_CIPHERTEXT_BYTES
            ) {
                android.util.Log.w(
                    "KryptoPassIcons",
                    "Icon asset not uploaded reason=icon_budget assets=$count bytes=$bytes",
                )
                throw SyncedVaultFailure("La bóveda alcanzó el límite de imágenes de icono. Elige un icono integrado.")
            }
            ledger.appendLocal(
                identity = localIdentity,
                recordId = recordId,
                expectedHeads = heads.map { it.revisionId }.sortedWith(BYTE_STRING_COMPARATOR),
                operation = Operation.WRITE,
                ciphertext = ciphertext.toByteString(),
            )
            android.util.Log.i("KryptoPassIcons", "Icon asset uploaded bytes=${png.size}")
            return true
        } finally {
            ciphertext.fill(0)
        }
    }

    /** Appends a signed tombstone only for one existing, conflict-free exact head set. */
    fun delete(entry: LocalVaultEntry): Revision {
        if (!entry.isEditable) {
            throw SyncedVaultFailure(readOnlyReason(entry))
        }
        val recordId = uuidBytes(entry.id)
        val currentHeads = ledger.heads(recordId).map { it.revisionId }.sortedWith(BYTE_STRING_COMPARATOR)
        if (currentHeads.isEmpty() || currentHeads.size > 1) {
            throw SyncedVaultFailure(
                if (currentHeads.size > 1) {
                    "Hay varias ramas para esta credencial. No se eliminará hasta resolver el conflicto."
                } else {
                    "La credencial ya no tiene una revisión actual. Recarga la bóveda antes de eliminarla."
                },
            )
        }
        if (currentHeads != entry.expectedSyncHeads.sortedWith(BYTE_STRING_COMPARATOR)) {
            throw SyncException(SyncError.HEAD_CONFLICT)
        }
        return ledger.appendLocal(
            identity = localIdentity,
            recordId = recordId,
            expectedHeads = entry.expectedSyncHeads,
            operation = Operation.DELETE,
            ciphertext = ByteArray(0).toByteString(),
        )
    }

    /**
     * Explicitly imports current legacy rows as one atomic initial batch.
     * It only reads SQLite, requires this ledger to be empty at commit, and leaves the backup intact.
     */
    fun migrateLegacyVault(
        legacy: VaultCiphertextRepository,
        unlockedKey: UnlockedOpenPgpKey,
    ): LegacyVaultMigrationResult {
        if (ledger.revisionCount() != 0) {
            throw SyncedVaultFailure("La bóveda Sync ya contiene datos; la migración requiere un destino vacío.")
        }
        val records = legacy.listIds().requireLegacy()
        if (records.size > MAX_INITIAL_BATCH_REVISIONS) {
            throw SyncedVaultFailure("La migración supera el límite atómico de revisiones. No se copió ningún registro.")
        }

        val revisions = ArrayList<Revision>(records.size)
        var ciphertextBytes = 0L
        for (record in records) {
            val stored = legacy.get(record.recordId).requireLegacy()
                ?: throw SyncedVaultFailure("La bóveda cambió durante la migración. No se copió ningún registro.")
            val ciphertext = stored.ciphertext
            try {
                ciphertextBytes += ciphertext.size
                if (ciphertextBytes > MAX_INITIAL_BATCH_CIPHERTEXT_BYTES) {
                    throw SyncedVaultFailure("La migración supera el límite atómico de tamaño. No se copió ningún registro.")
                }
                val plaintext = engine.decrypt(ciphertext, unlockedKey)
                try {
                    val entry = LocalVaultEntryCodec.decode(
                        plaintext,
                        record.recordId,
                        record.revision,
                        unlockedKey.fingerprint,
                    )
                    if (!entry.contentSupported || entry.kind == LocalEntryKind.UNSUPPORTED) {
                        throw SyncedVaultFailure("Hay contenido que Android todavía no puede editar. No se migró ningún registro.")
                    }
                    revisions += Revision.sign(
                        vaultId = localVaultId,
                        recordId = uuidBytes(record.recordId),
                        revisionId = freshRevisionId(revisions),
                        parents = emptyList(),
                        operation = Operation.WRITE,
                        ciphertext = ciphertext.toByteString(),
                        identity = localIdentity,
                    )
                } finally {
                    plaintext.fill(0)
                }
            } finally {
                ciphertext.fill(0)
            }
        }

        val encoded = RevisionCodec.encodeBatch(localVaultId, revisions)
        try {
            if (encoded.size > MAX_INITIAL_BATCH_ENCODED_BYTES) {
                throw SyncedVaultFailure("La migración supera el límite atómico de tamaño. No se copió ningún registro.")
            }
        } finally {
            encoded.fill(0)
        }

        // insertInitialBatch repeats the empty check inside the same transaction as all inserts.
        ledger.insertInitialBatch(revisions)
        return LegacyVaultMigrationResult(revisions.size)
    }

    private fun readOnlyReason(entry: LocalVaultEntry): String = when {
        entry.isTombstone -> "Esta credencial fue eliminada en una revisión Sync."
        entry.hasConflict -> "Hay varias ramas para esta credencial. No se editará hasta resolver el conflicto."
        !entry.contentSupported || entry.kind == LocalEntryKind.UNSUPPORTED ->
            "Este contenido incluye campos que Android todavía no puede editar; se conserva cifrado sin cambios."
        else -> "Esta credencial no se puede editar en su estado actual."
    }

    private fun freshRevisionId(existing: List<Revision>): ByteString {
        repeat(8) {
            val bytes = ByteArray(SYNC_ID_BYTES)
            random.nextBytes(bytes)
            val candidate = bytes.toByteString()
            bytes.fill(0)
            if (candidate != ZERO_ID && existing.none { it.revisionId == candidate }) return candidate
        }
        throw SyncException(SyncError.RANDOMNESS)
    }

    private fun uuidBytes(value: String): ByteString {
        val uuid = try {
            UUID.fromString(value)
        } catch (_: Exception) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
        if (uuid.toString() != value || value == ZERO_UUID) throw SyncException(SyncError.INVALID_REVISION)
        return ByteBuffer.allocate(SYNC_ID_BYTES)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()
            .toByteString()
    }

    private fun uuidFromBytes(value: ByteString): String {
        if (value.size != SYNC_ID_BYTES) throw SyncException(SyncError.INVALID_REVISION)
        val buffer = ByteBuffer.wrap(value.toByteArray())
        return UUID(buffer.long, buffer.long).toString()
    }

    private fun <T> SecurityResult<T>.requireLegacy(): T = when (this) {
        is SecurityResult.Success -> value
        is SecurityResult.Failure -> throw SyncedVaultFailure(when (code) {
            SecurityError.CORRUPT_RECORD, SecurityError.PROFILE_MISMATCH, SecurityError.KEY_PROFILE_MISMATCH ->
                "La bóveda local está dañada o no corresponde. No se modificó durante la migración."
            SecurityError.NOT_FOUND -> "La bóveda cambió durante la migración. No se copió ningún registro."
            SecurityError.SIZE_LIMIT_EXCEEDED -> "La bóveda supera el límite admitido. No se copió ningún registro."
            else -> "No se pudo leer la bóveda local. No se modificó durante la migración."
        })
    }

    companion object {
        private const val SYNC_ID_BYTES = 16
        private const val LOCKED_KEY_TITLE = "Clave bloqueada"
        const val LOCKED_REASON_PREFIX = "Bloqueada:"
        const val MAYBE_LOCKED_REASON = "Puede que necesite desbloquear una clave."
        const val FOREIGN_KEY_REASON_TEXT = "Cifrado con una clave que este teléfono no tiene."
        private const val FOREIGN_KEY_TITLE = "Cifrado con otra clave"
        private const val FOREIGN_KEY_REASON = "Cifrado con una clave que este teléfono no tiene."
        private const val UNREADABLE_TITLE = "Registro ilegible"
        private const val UNREADABLE_REASON = "No se pudo descifrar o leer este registro; se conserva sin cambios."
        private const val MAX_OPEN_PLAINTEXT_BYTES = 8L * 1024 * 1024
        private const val MAX_SYNC_CIPHERTEXT_BYTES = 2 * 1024 * 1024
        private const val MAX_INITIAL_BATCH_REVISIONS = 32
        private const val MAX_INITIAL_BATCH_CIPHERTEXT_BYTES = 8L * 1024 * 1024
        private const val MAX_INITIAL_BATCH_ENCODED_BYTES = 8 * 1024 * 1024
        private const val ZERO_UUID = "00000000-0000-0000-0000-000000000000"
        private val ZERO_ID = ByteArray(SYNC_ID_BYTES).toByteString()
        private val random = SecureRandom()
        private val BYTE_STRING_COMPARATOR = Comparator<ByteString> { left, right ->
            val count = minOf(left.size, right.size)
            for (index in 0 until count) {
                val a = left[index].toInt() and 0xff
                val b = right[index].toInt() and 0xff
                if (a != b) return@Comparator a - b
            }
            left.size - right.size
        }
    }
}
