package org.kryptopass.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.kryptopass.android.sync.KeyTransferToDesktop
import org.kryptopass.keyring.Expiry
import org.kryptopass.keyring.ExpiryTarget
import org.kryptopass.keyring.Fingerprint
import org.kryptopass.keyring.Keyring
import org.kryptopass.keyring.SubkeyUsage
import org.kryptopass.keyring.UserId

/** One key change the user chose; applied by [operationTransform] after the passphrase. */
sealed class KeyOperation(val title: String, val step: String, val confirm: String) {
    class SetExpiry(val days: Int, val target: ExpiryTarget) : KeyOperation("Cambiar caducidad", "set_expiry", "Cambiar")
    class AddUserId(val userId: String) : KeyOperation("Añadir identidad", "add_user_id", "Añadir")
    class PrimaryUserId(val userId: String) : KeyOperation("Identidad principal", "primary_user_id", "Usar como principal")
    class RevokeUserId(val userId: String) : KeyOperation("Revocar identidad", "revoke_user_id", "Revocar")
    class AddSubkey(val usage: SubkeyUsage, val days: Int) : KeyOperation("Añadir subclave", "add_subkey", "Añadir")
    class RevokeSubkey(val fingerprint: String) : KeyOperation("Revocar subclave", "revoke_subkey", "Revocar")
    class ChangePassphrase(val newPassphrase: CharArray) : KeyOperation("Cambiar contraseña", "change_passphrase", "Cambiar")
    object RevokeKey : KeyOperation("Revocar clave", "revoke_key", "Revocar definitivamente")
    object RevocationCertificate : KeyOperation("Certificado de revocación", "revocation_certificate", "Generar")
}

/** The keyring-core call for [operation]; validation errors surface as KeyringException. */
fun operationTransform(operation: KeyOperation): (Keyring, ByteArray, CharArray) -> ByteArray = { keyring, key, passphrase ->
    when (operation) {
        is KeyOperation.SetExpiry -> keyring.setExpiry(key, passphrase, Expiry.fromDays(operation.days), operation.target)
        is KeyOperation.AddUserId -> keyring.addUserId(key, passphrase, UserId.parse(operation.userId))
        is KeyOperation.PrimaryUserId -> keyring.setPrimaryUserId(key, passphrase, UserId.parse(operation.userId))
        is KeyOperation.RevokeUserId -> keyring.revokeUserId(key, passphrase, UserId.parse(operation.userId))
        is KeyOperation.AddSubkey -> keyring.addSubkey(key, passphrase, operation.usage, Expiry.fromDays(operation.days))
        is KeyOperation.RevokeSubkey -> keyring.revokeSubkey(key, passphrase, Fingerprint.parse(operation.fingerprint))
        is KeyOperation.ChangePassphrase -> keyring.changePassphrase(key, passphrase, operation.newPassphrase.copyOf())
        KeyOperation.RevokeKey -> keyring.revokeKey(key, passphrase)
        KeyOperation.RevocationCertificate -> error("revocation certificate does not edit the key")
    }
}

private val EXPIRY_CHOICES = listOf(30 to "30 días", 90 to "90 días", 365 to "1 año", 730 to "2 años", 0 to "Sin caducidad")

/** Picks the expiry for the primary key or a subkey, then hands the operation on. */
@Composable
fun ExpiryDialog(target: ExpiryTarget, onDismiss: () -> Unit, onChosen: (KeyOperation) -> Unit) {
    var days by remember { mutableIntStateOf(730) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cambiar caducidad") },
        text = { ExpiryChoices(days) { days = it } },
        confirmButton = { TextButton(onClick = { onChosen(KeyOperation.SetExpiry(days, target)) }) { Text("Continuar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun ExpiryChoices(days: Int, onChange: (Int) -> Unit) {
    Column {
        EXPIRY_CHOICES.forEach { (value, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = days == value, onClick = { onChange(value) })
                Text(label)
            }
        }
    }
}

@Composable
fun AddUserIdDialog(onDismiss: () -> Unit, onChosen: (KeyOperation) -> Unit) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    val userId = when {
        name.isBlank() -> email.trim()
        email.isBlank() -> name.trim()
        else -> "${name.trim()} <${email.trim()}>"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Añadir identidad") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(128) }, label = { Text("Nombre") }, singleLine = true)
                OutlinedTextField(email, { email = it.take(128) }, label = { Text("Correo") }, singleLine = true)
                if (userId.isNotEmpty()) Text(userId, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = userId.isNotEmpty(), onClick = { onChosen(KeyOperation.AddUserId(userId)) }) { Text("Continuar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
fun AddSubkeyDialog(onDismiss: () -> Unit, onChosen: (KeyOperation) -> Unit) {
    var usage by remember { mutableStateOf(SubkeyUsage.ENCRYPT) }
    var days by remember { mutableIntStateOf(730) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Añadir subclave") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Uso", style = MaterialTheme.typography.labelLarge)
                listOf(SubkeyUsage.ENCRYPT to "Cifrar (Cv25519)", SubkeyUsage.SIGN to "Firmar (Ed25519)", SubkeyUsage.AUTHENTICATE to "Autenticar (Ed25519)")
                    .forEach { (value, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = usage == value, onClick = { usage = value })
                            Text(label)
                        }
                    }
                if (usage == SubkeyUsage.ENCRYPT) {
                    InlineMessage(
                        "Una subclave de cifrado nueva se usará al guardar en el teléfono. Envía la clave a Desktop antes de seguir sincronizando.",
                        kind = MessageKind.Warning,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("Caducidad", style = MaterialTheme.typography.labelLarge)
                ExpiryChoices(days) { days = it }
            }
        },
        confirmButton = { TextButton(onClick = { onChosen(KeyOperation.AddSubkey(usage, days)) }) { Text("Continuar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** New passphrase twice in secure fields; the old one is asked afterwards like any operation. */
@Composable
fun NewPassphraseDialog(onDismiss: () -> Unit, onChosen: (KeyOperation) -> Unit) {
    val first = rememberTextFieldState()
    val second = rememberTextFieldState()
    DisposableEffect(Unit) { onDispose { first.clearText(); second.clearText() } }
    val matches = first.text.isNotEmpty() && first.text.toString() == second.text.toString()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nueva contraseña de la clave") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SecureField(first, "Nueva contraseña")
                SecureField(second, "Repite la contraseña")
                Text(
                    "Solo cambia la copia del teléfono. Envíala a Desktop si quieres la misma contraseña allí.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = matches, onClick = {
                val text = first.text
                val chars = CharArray(text.length) { text[it] }
                first.clearText()
                second.clearText()
                onChosen(KeyOperation.ChangePassphrase(chars))
            }) { Text("Continuar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun SecureField(state: TextFieldState, label: String) {
    OutlinedSecureTextField(
        state = state,
        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.NewPassword },
        label = { Text(label) },
        shape = RoundedCornerShape(14.dp),
    )
}

/** Live state of the phone → Desktop key transfer with start and cancel actions. */
@Composable
fun SendKeyToDesktopCard(onSend: () -> Unit) {
    val transfer by KeyTransferToDesktop.state.collectAsState()
    val extended = LocalKryptoColors.current
    KryptoCard {
        Text("Enviar mi clave a Desktop", style = MaterialTheme.typography.titleMedium, color = extended.textPrimary)
        Text(
            when (transfer.phase) {
                KeyTransferToDesktop.Phase.IDLE -> "Desktop la importa en GnuPG y la combina con la que ya tenga, sin quitar nada. Se envía protegida por su contraseña."
                KeyTransferToDesktop.Phase.PREPARING -> "Preparando…"
                KeyTransferToDesktop.Phase.WAITING_ACCEPTANCE -> "Acepta la clave en Desktop."
                KeyTransferToDesktop.Phase.SENDING -> "Enviando ${transfer.sentBytes / 1024} de ${transfer.totalBytes / 1024} KiB…"
                KeyTransferToDesktop.Phase.WAITING_RECEIPT -> "Desktop está importando la clave. Puede pedirte la contraseña allí."
                else -> transfer.message ?: transfer.phase.name
            },
            style = MaterialTheme.typography.bodyMedium,
            color = extended.textSecondary,
        )
        if (transfer.phase == KeyTransferToDesktop.Phase.SENDING && transfer.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { transfer.sentBytes.toFloat() / transfer.totalBytes },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (transfer.active) {
            KryptoButton("Cancelar envío", Icons.Outlined.Close, onClick = { KeyTransferToDesktop.sender?.cancel() })
        } else {
            KryptoButton("Enviar a Desktop", Icons.Outlined.Send, kind = ButtonKind.Primary, onClick = onSend)
        }
    }
}
