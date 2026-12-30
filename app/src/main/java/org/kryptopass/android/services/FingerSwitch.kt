package org.kryptopass.android.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.keystore.FingerState
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.Keystore
import org.kryptopass.screens.api.Outcome

/** Whether the finger opens the vault is for the keystore to say: it stops when the fingers or the password change. */
internal class FingerSwitch(private val keystore: Keystore, private val vaultKey: StateFlow<String?>) {
    private val mutable = MutableStateFlow(false)
    val on: StateFlow<Boolean> = mutable.asStateFlow()

    suspend fun set(on: Boolean): Outcome<Unit> {
        val key = (keystore.load() as? KeyList.Ready)?.keys?.find { it.fingerprint == vaultKey.value } ?: return Outcome.Failed(textOf(R.string.app_no_vault_yet))
        return (if (on) keystore.remember(key) else keystore.forget(key)).outcome().also { refresh() }
    }

    suspend fun refresh() {
        val key = (keystore.keys.value as? KeyList.Ready)?.keys?.find { it.fingerprint == vaultKey.value }
        val state = key?.let { keystore.fingerState(it) }
        if (keystore.keys.value !is KeyList.Loading) mutable.value = state is KeyAnswer.Done && state.value == FingerState.Ready
    }
}
