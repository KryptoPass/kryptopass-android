package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.kryptopass.android.R

/**
 * Receives the person's own key from a paired device in one step: the key's passphrase and one
 * biometric accept the offer, store the key and, unless left out, turn Sync on with the sender.
 */
@Composable
internal fun VaultKeyReceiveScreen(
    transferId: String,
    transfer: SyntheticKeyTransferSnapshot?,
    backend: DeviceBackendBridge?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.fragmentActivity() }
    val passphrase = remember(transferId) { TextFieldState() }
    var sync by remember(transferId) { mutableStateOf(true) }
    var syncAsked by remember(transferId) { mutableStateOf(false) }
    var details by remember(transferId) { mutableStateOf(false) }
    // Accepted, waiting for the key bytes: the import starts by itself when they arrive.
    var accepted by remember(transferId) { mutableStateOf(false) }
    var missing by remember(transferId) { mutableStateOf(false) }
    val phase = transfer?.phase
    val sender = transfer?.let {
        getSavedAlias(context, it.senderDeviceId) ?: org.kryptopass.android.pairing.PeerNames.get(it.senderDeviceId) ?: it.senderLabel
    }.orEmpty()
    val busy = accepted || phase == SyntheticKeyTransferPhase.IMPORTING
    val biometricTitle = stringResource(R.string.key_receive_biometric_title)
    val biometricSubtitle = stringResource(R.string.key_receive_biometric_subtitle)

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, passphrase) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) passphrase.clearText()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(backend, transferId) {
        onDispose {
            passphrase.clearText()
            backend?.cancelSyntheticKeyTransfer(transferId)
        }
    }

    fun store() {
        accepted = false
        val text = passphrase.text
        if (text.isEmpty() || backend == null) return
        val characters = CharArray(text.length) { text[it] }
        passphrase.clearText()
        syncAsked = sync
        android.util.Log.i("KryptoPassKeyTransfer", "Receive UI: storing the key sync=$sync")
        backend.importSyntheticKeyTransfer(transferId, characters, sync) { crypto ->
            authenticateSyntheticKey(activity, crypto, biometricTitle, biometricSubtitle)
        }
    }

    fun submit() {
        if (busy) return
        if (passphrase.text.isEmpty()) {
            missing = true
            return
        }
        when (phase) {
            SyntheticKeyTransferPhase.OFFERED ->
                accepted = backend?.decideSyntheticKeyTransfer(transferId, true) == true
            // The passphrase was wrong: the key is already here, only the import repeats.
            SyntheticKeyTransferPhase.IMPORT_READY -> store()
            else -> Unit
        }
    }

    LaunchedEffect(passphrase.text) { if (passphrase.text.isNotEmpty()) missing = false }
    LaunchedEffect(phase) { if (accepted && phase == SyntheticKeyTransferPhase.IMPORT_READY) store() }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (phase) {
            SyntheticKeyTransferPhase.OFFERED, SyntheticKeyTransferPhase.RECEIVING,
            SyntheticKeyTransferPhase.IMPORT_READY, SyntheticKeyTransferPhase.IMPORTING -> {
                Text(stringResource(R.string.key_receive_title, sender), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.key_receive_hint), style = MaterialTheme.typography.bodyMedium)
                SecurePassphraseField(
                    state = passphrase,
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.key_receive_passphrase),
                    enabled = !busy,
                    error = when {
                        missing -> stringResource(R.string.key_receive_passphrase_missing)
                        phase == SyntheticKeyTransferPhase.IMPORT_READY -> transfer.message
                        else -> null
                    },
                    onSubmit = ::submit,
                )
                ToggleRow(stringResource(R.string.key_receive_sync), sync, enabled = !busy) { sync = it }
                KryptoButton(
                    stringResource(
                        when {
                            busy -> R.string.key_receive_working
                            sync -> R.string.key_receive_accept_sync
                            else -> R.string.key_receive_accept
                        },
                    ),
                    Icons.Outlined.Fingerprint,
                    enabled = !busy && backend != null,
                    busy = busy,
                    kind = ButtonKind.Primary,
                    onClick = ::submit,
                )
                TextButton(onClick = {
                    android.util.Log.i("KryptoPassKeyTransfer", "Receive UI: rejected by the person phase=$phase")
                    passphrase.clearText()
                    backend?.cancelSyntheticKeyTransfer(transferId)
                    onDone()
                }) {
                    Text(stringResource(if (phase == SyntheticKeyTransferPhase.OFFERED) R.string.key_receive_reject else R.string.key_receive_cancel))
                }
                TextButton(onClick = { details = !details }) { Text(stringResource(R.string.key_receive_details)) }
                if (details) {
                    Text(
                        transfer.fingerprint.chunked(4).joinToString(" "),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            SyntheticKeyTransferPhase.COMPLETE, SyntheticKeyTransferPhase.UNCERTAIN -> {
                Text(stringResource(R.string.key_receive_done_title), style = MaterialTheme.typography.titleLarge)
                if (phase == SyntheticKeyTransferPhase.COMPLETE) {
                    ResultRow(true, stringResource(R.string.key_receive_done_key))
                } else {
                    ResultRow(false, transfer.message ?: stringResource(R.string.key_receive_done_uncertain, sender))
                }
                if (syncAsked) {
                    ResultRow(
                        transfer.syncEnabled,
                        stringResource(
                            if (transfer.syncEnabled) R.string.key_receive_done_sync else R.string.key_receive_done_sync_failed,
                            sender,
                        ),
                    )
                }
                KryptoButton(stringResource(R.string.key_receive_done_title), Icons.Outlined.Check, kind = ButtonKind.Primary, onClick = onDone)
            }
            else -> {
                Text(
                    if (transfer == null) stringResource(R.string.key_receive_inactive)
                    else transfer.message ?: stringResource(R.string.key_receive_failed),
                    style = MaterialTheme.typography.bodyLarge,
                )
                KryptoButton(stringResource(R.string.key_receive_close), Icons.Outlined.Close, kind = ButtonKind.Primary, onClick = onDone)
            }
        }
    }
}

@Composable
private fun ResultRow(ok: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
