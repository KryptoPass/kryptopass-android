package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.KeyPassphraseFailure
import org.kryptopass.android.vault.KeyPassphrases

/**
 * «Contraseña y huella» of one key: the single remembered passphrase, whether it opens the vault
 * and which computers may ask for it. What is shown comes from the hints; every change is checked
 * against the sealed keyring with the fingerprint (one read and one write).
 */
@Composable
internal fun KeyPassphraseDialog(
    fingerprint: String,
    passphrases: KeyPassphrases,
    authenticate: AuthenticateVault,
    notify: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val settings = remember(fingerprint, revision) { passphrases.hinted(fingerprint) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf(false) }
    var forVault by remember(revision) { mutableStateOf(if (settings.saved) settings.useForVault else true) }
    var kept by remember(revision) { mutableStateOf(settings.computers.map { it.deviceId }.toSet()) }
    val field = rememberTextFieldState()
    DisposableEffect(Unit) { onDispose { field.clearText() } }

    fun run(done: String?, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
                revision++
                replacing = false
                done?.let(notify)
            } catch (failure: KeyPassphraseFailure) {
                if (failure.reason == KeyPassphraseFailure.Reason.NOT_SAVED) revision++
                error = failure.message
            } finally { busy = false }
        }
    }

    fun save() {
        if (field.text.isEmpty()) return
        val text = field.text
        val chars = CharArray(text.length) { text[it] }
        field.clearText()
        run("Contraseña guardada.") {
            try { passphrases.remember(fingerprint, chars, forVault, authenticate) }
            finally { chars.fill('\u0000') }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = !busy,
            securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(
            modifier = Modifier.imePadding().padding(horizontal = 20.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = colors.cardBackground,
            border = BorderStroke(1.dp, colors.cardBorder),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Contraseña y huella", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                Text("…" + fingerprint.takeLast(16).chunked(4).joinToString(" "),
                    style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (!settings.saved || replacing) {
                    SecurePassphraseField(field, Modifier.fillMaxWidth(), enabled = !busy, onSubmit = ::save)
                    ToggleRow("Abrir la bóveda con huella", forVault, enabled = !busy) { forVault = it }
                    KryptoButton(if (replacing) "Reemplazar" else "Guardar", Icons.Outlined.Fingerprint,
                        enabled = !busy && field.text.isNotEmpty(), busy = busy, kind = ButtonKind.Primary, onClick = ::save)
                } else {
                    ToggleRow("Abrir la bóveda con huella", forVault, enabled = !busy) { forVault = it }
                    HorizontalDivider(color = colors.cardBorder)
                    Text("Equipos permitidos", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
                    if (settings.computers.isEmpty()) {
                        Text("Ninguno. Se permiten al responder su solicitud.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    settings.computers.forEach { computer ->
                        ToggleRow(computer.name, computer.deviceId in kept, subtitle = computer.deviceId.take(12).uppercase(), enabled = !busy) { on ->
                            kept = if (on) kept + computer.deviceId else kept - computer.deviceId
                        }
                    }
                    val changed = forVault != settings.useForVault || kept != settings.computers.map { it.deviceId }.toSet()
                    KryptoButton("Guardar cambios", Icons.Outlined.Fingerprint, enabled = !busy && changed, busy = busy, kind = ButtonKind.Primary) {
                        run("Cambios guardados.") { passphrases.configure(fingerprint, forVault, kept, forget = false, authenticate) }
                    }
                    TextButton(onClick = { replacing = true; error = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Reemplazar contraseña")
                    }
                    KryptoButton("Olvidar contraseña", Icons.Outlined.Delete, enabled = !busy, kind = ButtonKind.Danger) {
                        run("Contraseña olvidada.") { passphrases.configure(fingerprint, false, emptySet(), forget = true, authenticate) }
                    }
                }
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (replacing || !settings.saved) "Cancelar" else "Cerrar", color = colors.textSecondary)
                }
            }
        }
    }
}
