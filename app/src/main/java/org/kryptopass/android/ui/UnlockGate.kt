package org.kryptopass.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.LocalVaultController

/**
 * Lets any screen ask for an unlocked vault and continue with its action afterwards. The modal
 * is drawn by [UnlockGateHost] and reuses [LocalVaultController.unlock], so the passphrase
 * handling, the biometric prompt and the inline wrong-passphrase error are the existing ones.
 */
class UnlockGate internal constructor() {
    internal class Request(val reason: String, val onUnlocked: () -> Unit)

    internal var request by mutableStateOf<Request?>(null)
    internal var controller: LocalVaultController? = null

    /**
     * Runs [onUnlocked] now when the vault is open; otherwise shows the unlock modal with [reason]
     * and runs it exactly once after a successful unlock. Cancel, back or leaving the app drop
     * the request silently. While a modal is open a second call is ignored (the first wins).
     */
    fun requestUnlock(reason: String, onUnlocked: () -> Unit) {
        val vault = controller ?: return
        if (vault.state.value.unlocked) { onUnlocked(); return }
        if (request != null) return
        request = Request(reason, onUnlocked)
    }
}

/** The gate of the enclosing app; a screen outside [UnlockGateHost] gets one that never unlocks. */
val LocalUnlockGate = compositionLocalOf { UnlockGate() }

@Composable
internal fun rememberUnlockGate(controller: LocalVaultController): UnlockGate =
    remember(controller) { UnlockGate().also { it.controller = controller } }

/** Draws the unlock modal for the pending request and fires its continuation once. */
@Composable
internal fun UnlockGateHost(gate: UnlockGate, controller: LocalVaultController) {
    val snapshot by controller.state.collectAsState()
    val context = LocalContext.current
    val activity = remember(context) { context.fragmentActivity() }
    val owner = LocalLifecycleOwner.current
    val authenticate: AuthenticateVault = { crypto -> authenticateVault(activity, crypto) }
    val pending = gate.request

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) gate.request = null
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // Taking the request before calling it makes the continuation single-shot.
    LaunchedEffect(pending, snapshot.unlocked) {
        if (pending != null && snapshot.unlocked && gate.request === pending) {
            gate.request = null
            pending.onUnlocked()
        }
    }
    if (pending != null && !snapshot.unlocked) {
        UnlockPassphraseDialog(
            importing = false,
            busy = snapshot.busy,
            error = snapshot.error,
            message = pending.reason,
            onDismiss = { gate.request = null },
        ) { passphrase -> controller.unlock(passphrase, authenticate) }
    }
}
