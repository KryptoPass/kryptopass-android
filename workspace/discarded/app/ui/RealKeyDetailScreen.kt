package org.kryptopass.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.keyring.KeyInfo
import org.kryptopass.keyring.Keyring
import org.kryptopass.keyring.KeyringException
import org.kryptopass.keyring.SubkeyInfo
import org.kryptopass.keyring.ExpiryTarget
import org.kryptopass.keyring.Fingerprint
import org.kryptopass.android.vault.AuthenticateVault
import java.text.DateFormat
import java.util.Date

/** Reads the stored key's public metadata through keyring-core, off the main thread. */
@Composable
fun rememberStoredKeyInfo(controller: LocalVaultController, fingerprint: String?): KeyInfo? {
    var info by remember(fingerprint) { mutableStateOf<KeyInfo?>(null) }
    LaunchedEffect(fingerprint) {
        info = withContext(Dispatchers.Default) {
            val certificate = controller.publicCertificate() ?: return@withContext null
            try {
                Keyring().inspect(certificate)
            } catch (failure: KeyringException) {
                android.util.Log.w("KryptoPassKeyring", "Key inspection failed error=${failure.error}")
                null
            } finally {
                certificate.fill(0)
            }
        }
    }
    return info
}

private fun Date?.display(): String =
    this?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(it) } ?: "Sin caducidad"

private fun SubkeyInfo.uses(): String = listOfNotNull(
    "Certificar".takeIf { canCertify },
    "Firmar".takeIf { canSign },
    "Cifrar".takeIf { canEncrypt },
    "Autenticar".takeIf { canAuthenticate },
).joinToString(" · ").ifEmpty { "Sin usos" }

/** Detail of the key stored on this phone, styled like the original identity screen. */
@Composable
fun RealKeyDetailScreen(controller: LocalVaultController, notify: (String) -> Unit) {
    val snapshot by controller.state.collectAsState()
    val summary = snapshot.key ?: return
    val info = rememberStoredKeyInfo(controller, summary.fingerprint)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var chooser by remember { mutableStateOf<String?>(null) }
    var pendingOperation by remember { mutableStateOf<KeyOperation?>(null) }
    var confirmRevokeKey by remember { mutableStateOf(false) }
    var passphraseSettings by remember { mutableStateOf(false) }
    var revocationText by remember { mutableStateOf<String?>(null) }
    val activity = remember(context) { context.fragmentActivity() }
    val authenticate: AuthenticateVault = { crypto -> authenticateVault(activity, crypto) }
    val primary = info?.primaryUserId
    val name = primary?.name ?: primary?.id ?: summary.userIds.firstOrNull() ?: "Identidad OpenPGP"
    val primaryKey = info?.subkeys?.firstOrNull { it.primary }

    suspend fun armored(): String? = withContext(Dispatchers.Default) {
        val certificate = controller.publicCertificate() ?: return@withContext null
        try {
            Keyring().publicKeyArmored(certificate)
        } catch (failure: KeyringException) {
            android.util.Log.w("KryptoPassKeyring", "Public key export failed error=${failure.error}")
            null
        } finally {
            certificate.fill(0)
        }
    }
    val revocationSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pgp-keys")) { uri ->
        val text = revocationText
        revocationText = null
        if (uri == null || text == null) return@rememberLauncherForActivityResult
        scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.US_ASCII)) } != null
                }.getOrDefault(false)
            }
            notify(if (written) "Certificado de revocación guardado. Guárdalo en un lugar seguro." else "No se pudo guardar el archivo.")
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pgp-keys")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = armored() ?: return@launch notify("No se pudo exportar la clave pública.")
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.US_ASCII)) } != null
                }.getOrDefault(false)
            }
            notify(if (written) "Clave pública guardada." else "No se pudo guardar el archivo.")
        }
    }

    PageBody {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountCircle, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Column {
                Text(name, style = MaterialTheme.typography.headlineSmall)
                primary?.email?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        PrimaryScrollableTabRow(tab, edgePadding = 0.dp) {
            listOf(R.string.summary, R.string.identities, R.string.subkeys, R.string.recovery).forEachIndexed { index, title ->
                Tab(tab == index, { tab = index }, text = { Text(s(title)) })
            }
        }
        when (tab) {
            0 -> {
                KeyFact(s(R.string.key_type), s(if (summary.hasSecretKey) R.string.private_available else R.string.public_only))
                KeyFact(
                    s(R.string.key_status),
                    when {
                        info == null -> "Leyendo…"
                        info.revoked -> "Revocada"
                        info.expired -> "Caducada"
                        else -> s(R.string.valid_key)
                    },
                )
                KeyFact(s(R.string.fingerprint), summary.fingerprint.chunked(4).joinToString(" "), copy = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Huella", summary.fingerprint))
                    notify("Huella copiada.")
                })
                KeyFact(s(R.string.algorithm), primaryKey?.algorithm ?: "—")
                KeyFact("Creada", info?.createdAt?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(it) } ?: "—")
                KeyFact(s(R.string.expiry_date), info?.expiresAt.display())
                SectionTitle(s(R.string.manage))
                ActionRow("Copiar clave pública", Icons.Outlined.ContentCopy, "Para pegarla en otra app o servidor") {
                    scope.launch {
                        val text = armored() ?: return@launch notify("No se pudo exportar la clave pública.")
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Clave pública OpenPGP", text))
                        notify("Clave pública copiada.")
                    }
                }
                ActionRow("Compartir clave pública", Icons.Outlined.Share, "Envíala por correo, chat u otra app") {
                    scope.launch {
                        val text = armored() ?: return@launch notify("No se pudo exportar la clave pública.")
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        context.startActivity(Intent.createChooser(send, "Compartir clave pública"))
                    }
                }
                ActionRow(s(R.string.export_public), Icons.Outlined.FileDownload, "Guarda un archivo .asc") {
                    saver.launch("${summary.fingerprint.takeLast(16)}-public.asc")
                }
                ActionRow(s(R.string.change_expiry), Icons.Outlined.Event, "Clave principal") { chooser = "expiry" }
                ActionRow(s(R.string.change_passphrase), Icons.Outlined.Password, "Solo la copia del teléfono") { chooser = "passphrase" }
                ActionRow("Contraseña y huella", Icons.Outlined.Fingerprint, "Bóveda y equipos permitidos") { passphraseSettings = true }
                SectionTitle("Desktop")
                SendKeyToDesktopCard {
                    controller.withProtectedKeyForTransfer(authenticate) { fingerprint, key, certificate ->
                        val sender = org.kryptopass.android.sync.KeyTransferToDesktop.sender
                        if (sender == null) notify("Esta versión no puede enviar claves.")
                        else sender.start(fingerprint, key, certificate)?.let(notify)
                    }
                }
            }
            1 -> {
                if (info == null) Text("Leyendo identidades…")
                KryptoButton(s(R.string.add_identity), Icons.Outlined.PersonAdd, kind = ButtonKind.Primary) { chooser = "identity" }
                info?.userIds?.forEach { userId ->
                    KryptoCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(userId.id, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    userId.revoked -> "Revocada"
                                    userId.primary -> "Identidad principal"
                                    else -> "Identidad adicional"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                            if (!userId.revoked && !userId.primary) {
                                TextButton(onClick = { pendingOperation = KeyOperation.PrimaryUserId(userId.id) }) {
                                    Text(s(R.string.primary_identity))
                                }
                            }
                        }
                    }
                }
                val revocable = info?.userIds.orEmpty().filter { !it.revoked }
                if (revocable.isNotEmpty()) AdvancedSection("Irreversible: invalida la identidad para todos los que reciban la revocación.") {
                    revocable.forEach { userId ->
                        TextButton(onClick = { pendingOperation = KeyOperation.RevokeUserId(userId.id) }) {
                            Text("${s(R.string.revoke_identity)}: ${userId.id}", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            2 -> {
                if (info == null) Text("Leyendo subclaves…")
                KryptoButton(s(R.string.add_subkey), Icons.Outlined.Add, kind = ButtonKind.Primary) { chooser = "subkey" }
                info?.subkeys?.forEach { subkey ->
                    KryptoCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(s(if (subkey.primary) R.string.primary_key else R.string.subkeys), style = MaterialTheme.typography.titleMedium)
                            Text(subkey.algorithm, style = MaterialTheme.typography.bodyMedium)
                            Text(subkey.uses(), style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Creada ${subkey.createdAt?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(it) } ?: "—"} · " +
                                    if (subkey.expiresAt == null) "sin caducidad" else "caduca ${subkey.expiresAt.display()}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (subkey.revoked) Text("Revocada", color = MaterialTheme.colorScheme.error)
                            else if (subkey.expired) Text("Caducada", color = MaterialTheme.colorScheme.error)
                            Text(
                                subkey.fingerprint.value.chunked(4).joinToString(" "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!subkey.primary && !subkey.revoked) {
                                TextButton(onClick = { chooser = "expiry:${subkey.fingerprint.value}" }) { Text(s(R.string.change_expiry)) }
                            }
                        }
                    }
                }
                val revocable = info?.subkeys.orEmpty().filter { !it.primary && !it.revoked }
                if (revocable.isNotEmpty()) AdvancedSection("Irreversible: invalida la subclave para todos los que reciban la revocación.") {
                    revocable.forEach { subkey ->
                        TextButton(onClick = { pendingOperation = KeyOperation.RevokeSubkey(subkey.fingerprint.value) }) {
                            Text("${s(R.string.revoke_subkey)}: ${subkey.fingerprint.value.takeLast(8)}", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            else -> {
                InlineMessage("Guarda un certificado de revocación fuera del teléfono: si pierdes la clave o te la roban, publicarlo la invalida.")
                AdvancedSection("Irreversible: invalida la clave para todos los que reciban la revocación.") {
                    KryptoButton(s(R.string.revocation_certificate), Icons.Outlined.Description, kind = ButtonKind.Primary) {
                        pendingOperation = KeyOperation.RevocationCertificate
                    }
                    TextButton(onClick = { confirmRevokeKey = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(s(R.string.revoke_key), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    when (val choosing = chooser) {
        "expiry" -> ExpiryDialog(ExpiryTarget.Primary, onDismiss = { chooser = null }) { chooser = null; pendingOperation = it }
        "passphrase" -> NewPassphraseDialog(onDismiss = { chooser = null }) { chooser = null; pendingOperation = it }
        "subkey" -> AddSubkeyDialog(onDismiss = { chooser = null }) { chooser = null; pendingOperation = it }
        "identity" -> AddUserIdDialog(onDismiss = { chooser = null }) { chooser = null; pendingOperation = it }
        null -> Unit
        else -> if (choosing.startsWith("expiry:")) {
            val subkey = Fingerprint.parse(choosing.removePrefix("expiry:"))
            ExpiryDialog(ExpiryTarget.Subkeys(listOf(subkey)), onDismiss = { chooser = null }) { chooser = null; pendingOperation = it }
        }
    }
    if (confirmRevokeKey) ConfirmDialog(
        s(R.string.revoke_key),
        "La clave quedará revocada para siempre. Desktop y quienes tengan tu clave pública dejarán de usarla cuando reciban la revocación. Tu bóveda seguirá abriéndose.",
        "Continuar",
        onDismiss = { confirmRevokeKey = false },
        onConfirm = { confirmRevokeKey = false; pendingOperation = KeyOperation.RevokeKey },
    )
    if (passphraseSettings) {
        KeyPassphraseDialog(summary.fingerprint, controller.passphrases, authenticate, notify, onDismiss = { passphraseSettings = false })
    }
    pendingOperation?.let { operation ->
        UnlockPassphraseDialog(
            importing = false,
            busy = snapshot.busy,
            error = snapshot.error,
            title = operation.title,
            confirmLabel = operation.confirm,
            onDismiss = {
                (operation as? KeyOperation.ChangePassphrase)?.newPassphrase?.fill('\u0000')
                pendingOperation = null
            },
        ) { passphrase ->
            if (operation == KeyOperation.RevocationCertificate) {
                controller.revocationCertificate(passphrase, authenticate) { certificate ->
                    pendingOperation = null
                    revocationText = certificate
                    revocationSaver.launch("${summary.fingerprint.takeLast(16)}-revocation.asc")
                }
            } else {
                controller.editKey(passphrase, authenticate, operation.step, operationTransform(operation)) {
                    (operation as? KeyOperation.ChangePassphrase)?.newPassphrase?.fill('\u0000')
                    pendingOperation = null
                    notify("Clave actualizada en el teléfono. Envíala a Desktop para que use la misma versión.")
                }
            }
        }
    }
}

/** Revocation is permanent, so it sits behind an explicit expander with a one-line warning. */
@Composable
private fun AdvancedSection(warning: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Ocultar avanzado" else "Avanzado") }
    if (expanded) {
        InlineMessage(warning, kind = MessageKind.Warning)
        Column { content() }
    }
}

@Composable
private fun KeyFact(label: String, value: String, copy: (() -> Unit)? = null) {
    val extended = LocalKryptoColors.current
    KryptoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = extended.textSecondary)
                Text(value, style = MaterialTheme.typography.bodyLarge, color = extended.textPrimary)
            }
            if (copy != null) IconButton(onClick = copy) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "Copiar $label", tint = extended.textPrimary)
            }
        }
    }
}
