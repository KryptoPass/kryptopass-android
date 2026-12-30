package org.kryptopass.android.platform

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import kotlinx.coroutines.flow.StateFlow
import org.kryptopass.android.R
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.Keystore
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.done

/**
 * That whoever holds the phone is its owner, before something that cannot be undone or that takes a key or the vault out
 * of it: linking, unlinking, sending or copying a key, renewing, revoking or deleting it, and saving a copy of the vault.
 */
class Confirm(private val context: Context, private val keystore: Keystore, private val vaultKey: StateFlow<String?>) {
    /** @param title what it is for, as the person reads it: «Eliminar la clave». */
    suspend fun owner(title: String, detail: String? = null): Outcome<Unit> {
        // Without a lock in the phone there is nothing of Android to ask for.
        if (!context.getSystemService(KeyguardManager::class.java).isDeviceSecure) return byPassword(title)
        return when (val said = Finger.show(title, detail, null)) {
            is Finger.Said.Yes -> done
            is Finger.Said.No -> if (said.code in CLOSED) Outcome.Cancelled else Outcome.Failed(said.message.toString().ifEmpty { textOf(R.string.app_not_owner) })
        }
    }

    private suspend fun byPassword(title: String): Outcome<Unit> {
        val keys = (keystore.load() as? KeyList.Ready)?.keys ?: return Outcome.Failed(textOf(R.string.app_not_owner))
        if (keys.isEmpty()) return done // Nothing to protect yet.
        // Without knowing which one opens the vault, no other password will do.
        val key = keys.find { it.fingerprint == vaultKey.value } ?: return Outcome.Failed(textOf(R.string.app_not_owner))
        if (!key.hasPassword) return Outcome.Failed(textOf(R.string.app_no_screen_lock))
        var wrong = false
        while (true) {
            val password = Questions.password(title, textOf(R.string.app_vault_password), wrong) ?: return Outcome.Cancelled
            when (keystore.unlock(key, password)) {
                is KeyAnswer.Done -> return done
                KeyAnswer.WrongPassword -> wrong = true
                KeyAnswer.Cancelled, KeyAnswer.Locked -> return Outcome.Cancelled
                else -> return Outcome.Failed(textOf(R.string.app_not_owner))
            }
        }
    }

    private companion object {
        val CLOSED = setOf(BiometricPrompt.BIOMETRIC_ERROR_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED)
    }
}
