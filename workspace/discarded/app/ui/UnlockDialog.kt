package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.LocalVaultController

/**
 * Unlock or import prompt styled like the app's cards. The passphrase lives only in a
 * secure field state and leaves it as a CharArray that the caller must wipe.
 */
@Composable
fun UnlockPassphraseDialog(
    importing: Boolean,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    title: String? = null,
    confirmLabel: String? = null,
    message: String? = null,
    onUseBiometrics: (() -> Unit)? = null,
    rememberPassword: Boolean? = null,
    onRememberPassword: (Boolean) -> Unit = {},
    onSubmit: (CharArray) -> Unit,
) {
    val extended = LocalKryptoColors.current
    val state = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    var typing by remember { mutableStateOf(onUseBiometrics == null) }
    // The field never outlives the dialog, even if the composition is abandoned.
    DisposableEffect(Unit) { onDispose { state.clearText() } }
    LaunchedEffect(typing) { if (typing) focus.requestFocus() }

    fun submit() {
        if (busy || state.text.isEmpty()) return
        val text = state.text
        val passphrase = CharArray(text.length) { text[it] }
        state.clearText()
        onSubmit(passphrase)
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = !busy,
            securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
    ) {
        Surface(
            modifier = Modifier.imePadding().padding(horizontal = 20.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = extended.cardBackground,
            border = BorderStroke(1.dp, extended.cardBorder),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    title ?: if (importing) "Importar identidad OpenPGP" else "Desbloquear bóveda",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    color = extended.textPrimary, textAlign = TextAlign.Center,
                )
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary, textAlign = TextAlign.Center)
                }
                if (!typing && onUseBiometrics != null) {
                    error?.let { InlineMessage(it, kind = MessageKind.Error) }
                    KryptoButton("Usar huella", Icons.Outlined.Fingerprint, enabled = !busy, busy = busy,
                        kind = ButtonKind.Primary, onClick = onUseBiometrics)
                    TextButton(onClick = { typing = true }, enabled = !busy) { Text("Escribir contraseña") }
                } else {
                    SecurePassphraseField(
                        state = state,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        enabled = !busy,
                        error = error,
                        onSubmit = ::submit,
                    )
                    if (rememberPassword != null) {
                        PassphraseOption("Recordar y abrir con huella", "Una contraseña por clave.",
                            rememberPassword, !busy, onRememberPassword)
                    }
                    KryptoButton(confirmLabel ?: if (importing) "Importar y proteger" else "Desbloquear", Icons.Outlined.Fingerprint, enabled = !busy && state.text.isNotEmpty(), busy = busy, kind = ButtonKind.Primary, onClick = ::submit)
                    if (onUseBiometrics != null) TextButton(onClick = { typing = false }, enabled = !busy) { Text("Usar huella") }
                }
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancelar", color = extended.textSecondary)
                }
            }
        }
    }
}

/** Asks for the passphrase of a key that is going to sign; a remembered one is not used for this. */
@Composable
internal fun KeySignatureDialog(
    controller: LocalVaultController,
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onSubmit: (CharArray) -> Unit,
) {
    val snapshot by controller.state.collectAsState()
    // An error of an earlier operation is not about this one.
    var tried by remember { mutableStateOf(false) }
    UnlockPassphraseDialog(
        importing = false, busy = snapshot.busy, error = snapshot.error.takeIf { tried }, onDismiss = onDismiss,
        title = title, confirmLabel = confirmLabel, message = message,
    ) { tried = true; onSubmit(it) }
}

/** A checkbox row for what to do with a passphrase being typed. */
@Composable
fun PassphraseOption(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    val extended = LocalKryptoColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChecked),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = extended.textPrimary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
        }
    }
}

/**
 * Unlocks the vault ([fingerprint] null: every key the passphrase opens) or one key. With a
 * passphrase remembered for the vault it asks for the fingerprint right away; typing stays one
 * tap away and can remember what was typed.
 */
@Composable
internal fun VaultUnlockDialog(
    controller: LocalVaultController,
    authenticate: AuthenticateVault,
    fingerprint: String?,
    onDismiss: () -> Unit,
    title: String? = null,
    confirmLabel: String? = null,
    message: String? = null,
) {
    val snapshot by controller.state.collectAsState()
    val remembered = remember(fingerprint) {
        if (fingerprint != null) controller.passphrases.usesForVault(fingerprint)
        else controller.state.value.keys.any { controller.passphrases.usesForVault(it.fingerprint) }
    }
    var keep by remember { mutableStateOf(false) }
    fun useBiometrics() {
        if (fingerprint != null) controller.unlockKey(fingerprint, CharArray(0), authenticate, useRemembered = true)
        else controller.unlock(CharArray(0), authenticate, useRemembered = true)
    }
    LaunchedEffect(Unit) { if (remembered) useBiometrics() }
    UnlockPassphraseDialog(
        importing = false,
        busy = snapshot.busy,
        error = snapshot.error,
        onDismiss = onDismiss,
        title = title,
        confirmLabel = confirmLabel,
        message = message,
        onUseBiometrics = if (remembered) ::useBiometrics else null,
        rememberPassword = keep,
        onRememberPassword = { keep = it },
    ) { passphrase ->
        if (fingerprint != null) controller.unlockKey(fingerprint, passphrase, authenticate, remember = keep)
        else controller.unlock(passphrase, authenticate, remember = keep)
    }
}
