package org.kryptopass.android.vault

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.storage.*
import org.kryptopass.openpgp.OpenPgpEngine
import java.util.Locale
import java.util.UUID

data class KeyPassphraseSettings(val saved: Boolean, val useForVault: Boolean, val computers: List<PassphraseComputer>)

class KeyPassphraseFailure(message: String, val reason: Reason = Reason.OTHER) : Exception(message) {
    enum class Reason { NOT_SAVED, NOT_ALLOWED, CANCELLED, WRONG_PASSPHRASE, OTHER }
}

/**
 * One optional remembered passphrase per identity, shared by the local vault and by the approvals
 * of each permitted computer. The credential and its policy live inside the biometric-sealed
 * keyring; the preferences here are display hints that never grant access.
 */
class KeyPassphrases(context: Context) {
    private val context = context.applicationContext
    private val ring = OpenPgpKeyRing(this.context)
    private val engine = OpenPgpEngine()
    private val hints = this.context.getSharedPreferences("key-passphrase-hints-v1", Context.MODE_PRIVATE)
    private val consents = this.context.getSharedPreferences("key-passphrase-consents-v1", Context.MODE_PRIVATE)

    fun hasSaved(fingerprint: String): Boolean = hints.getBoolean("saved:$fingerprint", false)
    fun usesForVault(fingerprint: String): Boolean = hints.getBoolean("local:$fingerprint", false)
    fun clearHint(fingerprint: String) {
        hints.edit().remove("saved:$fingerprint").remove("local:$fingerprint").remove("pcs:$fingerprint").commit()
    }

    /** What the last authenticated read or write saw, minus permissions revoked since. No biometrics. */
    fun hinted(fingerprint: String): KeyPassphraseSettings {
        val saved = hasSaved(fingerprint)
        val computers = if (!saved) emptyList() else hints.getStringSet("pcs:$fingerprint", emptySet()).orEmpty()
            .mapNotNull { line ->
                val parts = line.split('|', limit = 3)
                if (parts.size == 3) PassphraseComputer(parts[0], parts[2], parts[1]) else null
            }.filter { it.consent == consent(it.deviceId) }.sortedBy { it.name.lowercase(Locale.ROOT) }
        return KeyPassphraseSettings(saved, usesForVault(fingerprint), computers)
    }

    fun isComputerAllowed(fingerprint: String, deviceId: String): Boolean =
        hinted(fingerprint).computers.any { it.deviceId == deviceId.lowercase(Locale.ROOT) }

    /** Fingerprints whose remembered passphrase this computer may ask for, by the hints. */
    fun allowedFor(deviceId: String): List<String> = hints.all.keys.filter { it.startsWith("pcs:") }
        .map { it.removePrefix("pcs:") }.filter { isComputerAllowed(it, deviceId) }.sorted()

    fun fingerprintFor(keyInfo: String): String? {
        val grip = grip(keyInfo) ?: run {
            Log.i(TAG, "Key lookup: not a keygrip key_info_chars=${keyInfo.length} prefix=${keyInfo.take(2)}")
            return null
        }
        // Keygrips are public identifiers derived from public keys; logging them is safe.
        val identities = try {
            ring.readIdentities().required("identities")
        } catch (failure: Exception) {
            Log.w(TAG, "Key lookup: identities unreadable reason=${failure.javaClass.simpleName}")
            return null
        }
        val matches = identities.filter { identity ->
            val grips = try {
                engine.certificateKeyGrips(identity.publicCertificate)
            } catch (failure: Exception) {
                Log.w(TAG, "Key lookup: keygrips failed key=${identity.fingerprint.takeLast(8)} reason=${failure.javaClass.simpleName} message=${failure.message}")
                emptySet()
            }
            Log.i(TAG, "Key lookup: key=${identity.fingerprint.takeLast(8)} grips=${grips.joinToString { it.take(8) }}")
            grip in grips
        }
        Log.i(TAG, "Key lookup: requested=${grip.take(8)} identities=${identities.size} matches=${matches.size}")
        return matches.singleOrNull()?.fingerprint
    }

    /**
     * Withdraws what this computer (or every computer, with null) was permitted. Synchronous and
     * without biometrics: the sealed credential keeps the stale permission, which no longer matches.
     * The passphrase itself stays for the vault and for the other computers.
     */
    fun revokeComputer(deviceId: String?) {
        val edit = consents.edit()
        if (deviceId == null) edit.putString("all", UUID.randomUUID().toString())
        else edit.putString(deviceId.lowercase(Locale.ROOT), UUID.randomUUID().toString())
        if (!edit.commit()) throw KeyPassphraseFailure("No se pudo revocar el permiso del equipo.")
        Log.i(TAG, "Key passphrase: permission revoked computer=${deviceId?.take(8) ?: "all"}")
    }

    private fun consent(deviceId: String): String =
        consents.getString("all", "0") + ":" + consents.getString(deviceId.lowercase(Locale.ROOT), "0")

    private fun validComputers(value: RememberedPassphrase): List<PassphraseComputer> =
        value.computers.filter { it.consent == consent(it.deviceId) }

    /** Authoritative settings, read with biometrics. */
    suspend fun settings(fingerprint: String, authenticate: AuthenticateVault): KeyPassphraseSettings {
        val blocks = read(authenticate)
        try {
            val value = blocks.key(fingerprint).remembered
            hint(fingerprint, value)
            return KeyPassphraseSettings(value != null, value?.useForVault == true, value?.let(::validComputers).orEmpty())
        } finally { blocks.wipeAll() }
    }

    /** The caller owns and wipes [passphrase]. Validation happens before any credential is persisted. */
    suspend fun remember(
        fingerprint: String,
        passphrase: CharArray,
        useForVault: Boolean?,
        authenticate: AuthenticateVault,
        computer: Pair<String, String>? = null,
        keyInfo: String? = null,
        stillAllowed: () -> Boolean = { true },
    ) {
        val blocks = read(authenticate)
        try { rememberFromBlocks(blocks, listOf(fingerprint), passphrase, useForVault, authenticate, computer, keyInfo, stillAllowed) }
        finally { blocks.wipeAll() }
    }

    /**
     * Saves [passphrase] for every identity in [fingerprints] with one write. [useForVault] null
     * keeps what the identity had, or enables it when the passphrase opens the vault key.
     * [computer] (device id, visible name) is also permitted to ask for it.
     */
    internal suspend fun rememberFromBlocks(
        blocks: List<ProtectedKeyBlock>, fingerprints: List<String>, passphrase: CharArray,
        useForVault: Boolean?, authenticate: AuthenticateVault,
        computer: Pair<String, String>? = null, keyInfo: String? = null,
        stillAllowed: () -> Boolean = { true },
    ) {
        val values = LinkedHashMap<String, RememberedPassphrase?>()
        val device = computer?.first?.lowercase(Locale.ROOT)
        try {
            for (fingerprint in fingerprints.distinct()) {
                val block = blocks.key(fingerprint)
                val grips = withContext(Dispatchers.Default) { engine.verifiedKeyGrips(block.bytes, passphrase, fingerprint) }
                if (grips.isEmpty() || (keyInfo != null && grip(keyInfo) !in grips)) {
                    Log.w(TAG, "Key passphrase: not saved reason=does_not_open grips=${grips.size} for_request=${keyInfo != null}")
                    throw KeyPassphraseFailure("La contraseña no abre esta clave. No se guardó.", KeyPassphraseFailure.Reason.WRONG_PASSPHRASE)
                }
                val local = when (useForVault) {
                    true -> { verifyLocal(block, passphrase); true }
                    false -> false
                    null -> block.remembered?.useForVault ?: opensLocally(block, passphrase)
                }
                val peers = (block.remembered?.let(::validComputers).orEmpty().filter { it.deviceId != device } +
                    listOfNotNull(device?.let { PassphraseComputer(it, cleanName(computer.second), consent(it)) }))
                    .takeLast(MAX_COMPUTERS)
                val bytes = PassphraseEncoding.bytes(passphrase)
                try { values[fingerprint] = RememberedPassphrase(bytes, local, grips, peers) }
                catch (failure: IllegalArgumentException) {
                    Log.w(TAG, "Key passphrase: not saved reason=out_of_bounds bytes=${bytes.size} grips=${grips.size}")
                    bytes.fill(0)
                    throw KeyPassphraseFailure("La contraseña debe tener entre 1 y 1024 bytes.")
                }
            }
            write(blocks, values, authenticate, stillAllowed)
            Log.i(TAG, "Key passphrase: saved keys=${values.size} computer=${device?.take(8) ?: "none"}")
        } finally { values.values.forEach { it?.wipe() } }
    }

    suspend fun configure(
        fingerprint: String,
        useForVault: Boolean,
        computers: Set<String>,
        forget: Boolean,
        authenticate: AuthenticateVault,
    ) {
        val blocks = read(authenticate)
        var next: RememberedPassphrase? = null
        try {
            val block = blocks.key(fingerprint)
            val current = block.remembered ?: run {
                hint(fingerprint, null)
                throw KeyPassphraseFailure("No hay contraseña guardada para esta clave.", KeyPassphraseFailure.Reason.NOT_SAVED)
            }
            if (!forget) {
                if (useForVault && !current.useForVault) {
                    val chars = PassphraseEncoding.chars(current.bytes)
                    try { verifyLocal(block, chars) } finally { chars.fill('\u0000') }
                }
                next = RememberedPassphrase(current.bytes.copyOf(), useForVault, current.verifiedGrips,
                    validComputers(current).filter { it.deviceId in computers })
            }
            write(blocks, mapOf(fingerprint to next), authenticate)
            Log.i(TAG, "Key passphrase: configured forget=$forget vault=${next?.useForVault} computers=${next?.computers?.size ?: 0}")
        } finally { next?.wipe(); blocks.wipeAll() }
    }

    /**
     * Returns only the requested secret, after this request's own biometric read. Private key
     * blocks never leave this operation. The caller wipes the result.
     */
    suspend fun forApproval(
        fingerprint: String,
        keyInfo: String,
        deviceId: String,
        name: String,
        authorizeComputer: Boolean,
        authenticate: AuthenticateVault,
        stillAllowed: () -> Boolean,
    ): ByteArray {
        val device = deviceId.lowercase(Locale.ROOT)
        val expectedConsent = consent(device)
        val blocks = read(authenticate)
        try {
            val resolved = withContext(Dispatchers.IO) { fingerprintFor(keyInfo) }
            if (resolved != fingerprint) throw KeyPassphraseFailure("La clave solicitada cambió.")
            val value = blocks.key(fingerprint).remembered ?: run {
                hint(fingerprint, null)
                Log.i(TAG, "Key passphrase: approval refused reason=not_saved")
                throw KeyPassphraseFailure("No hay contraseña guardada para esta clave. Escríbela.", KeyPassphraseFailure.Reason.NOT_SAVED)
            }
            if (grip(keyInfo) !in value.verifiedGrips) {
                Log.w(TAG, "Key passphrase: approval refused reason=grip_not_verified")
                throw KeyPassphraseFailure("La contraseña guardada no se verificó para esta subclave. Escríbela.", KeyPassphraseFailure.Reason.NOT_SAVED)
            }
            val allowed = validComputers(value).any { it.deviceId == device }
            if (!allowed) {
                if (!authorizeComputer) {
                    hint(fingerprint, value)
                    Log.i(TAG, "Key passphrase: approval refused reason=computer_not_allowed computer=${device.take(8)}")
                    throw KeyPassphraseFailure("Activa «Permitir en este equipo» para enviarla.", KeyPassphraseFailure.Reason.NOT_ALLOWED)
                }
                val next = RememberedPassphrase(value.bytes.copyOf(), value.useForVault, value.verifiedGrips,
                    (validComputers(value).filter { it.deviceId != device } + PassphraseComputer(device, cleanName(name), expectedConsent))
                        .takeLast(MAX_COMPUTERS))
                try { write(blocks, mapOf(fingerprint to next), authenticate) { stillAllowed() && consent(device) == expectedConsent } }
                finally { next.wipe() }
                Log.i(TAG, "Key passphrase: computer permitted computer=${device.take(8)}")
            }
            if (!stillAllowed() || consent(device) != expectedConsent) throw KeyPassphraseFailure("La solicitud ya no está abierta.")
            Log.i(TAG, "Key passphrase: released for approval computer=${device.take(8)} newly_permitted=${!allowed}")
            return value.bytes.copyOf()
        } finally { blocks.wipeAll() }
    }

    private suspend fun verifyLocal(block: ProtectedKeyBlock, chars: CharArray) {
        if (!opensLocally(block, chars)) {
            throw KeyPassphraseFailure("Esta contraseña no abre la bóveda con esa clave.", KeyPassphraseFailure.Reason.WRONG_PASSPHRASE)
        }
    }

    private suspend fun opensLocally(block: ProtectedKeyBlock, chars: CharArray): Boolean = try {
        withContext(Dispatchers.Default) { engine.unlockPrivateKey(block.bytes, chars, block.fingerprint).close() }
        true
    } catch (_: org.kryptopass.openpgp.OpenPgpException) { false }

    private suspend fun read(authenticate: AuthenticateVault): List<ProtectedKeyBlock> {
        val pending = withContext(Dispatchers.IO) { ring.prepareUnlockAll().required("prepare_read") }
        try {
            val cipher = authenticate(pending.cryptoObject) ?: throw cancelled("read")
            return withContext(Dispatchers.IO) { pending.finish(cipher).required("read") }
        } finally { pending.close() }
    }

    private suspend fun write(
        blocks: List<ProtectedKeyBlock>, values: Map<String, RememberedPassphrase?>,
        authenticate: AuthenticateVault, stillAllowed: () -> Boolean = { true },
    ) {
        if (!stillAllowed()) throw KeyPassphraseFailure("La solicitud ya no está abierta.")
        val pending = withContext(Dispatchers.IO) { ring.prepareRemembered(blocks, values).required("prepare_write") }
        try {
            val cipher = authenticate(pending.cryptoObject) ?: throw cancelled("write")
            withContext(Dispatchers.IO) {
                if (!stillAllowed()) throw KeyPassphraseFailure("La solicitud ya no está abierta.")
                pending.finish(cipher).required("write")
                values.forEach { (fingerprint, value) -> hint(fingerprint, value) }
            }
        } finally { pending.close() }
    }

    private fun cancelled(stage: String): KeyPassphraseFailure {
        Log.i(TAG, "Key passphrase: biometric cancelled stage=$stage")
        return KeyPassphraseFailure("Operación cancelada.", KeyPassphraseFailure.Reason.CANCELLED)
    }

    private fun hint(fingerprint: String, value: RememberedPassphrase?) {
        val computers = value?.let(::validComputers).orEmpty().map { "${it.deviceId}|${it.consent}|${it.name}" }.toSet()
        hints.edit().putBoolean("saved:$fingerprint", value != null)
            .putBoolean("local:$fingerprint", value?.useForVault == true)
            .putStringSet("pcs:$fingerprint", computers).commit()
    }

    private fun cleanName(name: String): String =
        name.filter { !it.isISOControl() }.trim().take(128).ifEmpty { "Equipo" }

    private fun List<ProtectedKeyBlock>.key(fingerprint: String) = singleOrNull { it.fingerprint == fingerprint }
        ?: throw KeyPassphraseFailure("La clave ya no está en este teléfono.")

    private fun <T> SecurityResult<T>.required(stage: String): T = when (this) {
        is SecurityResult.Success -> value
        is SecurityResult.Failure -> {
            Log.w(TAG, "Key passphrase: keyring access failed stage=$stage code=$code")
            throw KeyPassphraseFailure(
                if (stage == "write" || stage == "prepare_write") "Las claves cambiaron durante la operación. Vuelve a intentarlo."
                else "No se pudo acceder al almacén de claves. Vuelve a intentarlo.",
            )
        }
    }

    companion object {
        private const val TAG = "KryptoPassVault"
        private const val MAX_COMPUTERS = 32

        /** Keygrip of `n/<keygrip>` or `s/<keygrip>` (SSH): what gpg-agent sends for a real key. */
        fun grip(keyInfo: String): String? = keyInfo.takeIf { it.matches(Regex("[ns]/[0-9A-Fa-f]{40}")) }
            ?.substring(2)?.uppercase(Locale.ROOT)

        /** The per-computer store this one replaces: its files and Keystore key are deleted. */
        fun purgeLegacyApprovalStore(context: Context) {
            val root = java.io.File(context.applicationContext.noBackupFilesDir, "approval-passphrases")
            if (!root.exists()) return
            val ok = root.deleteRecursively()
            runCatching {
                java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    .deleteEntry("kryptopass-approval-passphrases-v1")
            }
            Log.i(TAG, "Key passphrase: per-computer approval store removed ok=$ok")
        }
    }
}
