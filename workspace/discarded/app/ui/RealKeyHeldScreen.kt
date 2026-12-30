@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.kryptopass.android.sync.KeyTransferToDesktop
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.LocalVaultController

/**
 * The keys held on this phone: one card per identity with plain status chips, one visible action
 * that fits its state and a "⋮" menu. Removing a key here only deletes it from this phone.
 */
@Composable
fun HeldKeysScreen(
    controller: LocalVaultController,
    notify: (String) -> Unit,
    openAdvanced: (String) -> Unit,
    openImport: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    val snapshot by controller.state.collectAsState()
    val transfer by KeyTransferToDesktop.state.collectAsState()
    val context = LocalContext.current
    val activity = remember(context) { context.fragmentActivity() }
    val authenticate: AuthenticateVault = { crypto -> authenticateVault(activity, crypto) }
    var unlocking by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var passphraseSettings by remember { mutableStateOf<String?>(null) }
    val keys = snapshot.keys
    // The default key only encrypts new entries; it never decides what Sync exchanges.
    var defaultFingerprint by remember(keys.map { it.fingerprint }) { mutableStateOf(controller.defaultFingerprint()) }

    // The unlock dialog closes itself once its key is open; a wrong passphrase keeps it with the error.
    LaunchedEffect(snapshot.openFingerprints, unlocking) {
        if (unlocking != null && unlocking in snapshot.openFingerprints) unlocking = null
    }

    PageList(state = listState) {
        item {
            ScreenHeader(
                title = "Claves",
                subtitle = "Estas son las claves de este teléfono. Quitar una clave solo la borra de aquí.",
            )
        }
        snapshot.error?.takeIf { unlocking == null }?.let { message ->
            item { InlineMessage(message, kind = MessageKind.Error) }
        }
        if (transfer.active || transfer.phase != KeyTransferToDesktop.Phase.IDLE) item {
            KryptoCard {
                Text(
                    when (transfer.phase) {
                        KeyTransferToDesktop.Phase.PREPARING -> "Preparando el envío…"
                        KeyTransferToDesktop.Phase.WAITING_ACCEPTANCE -> "Acepta la clave en Desktop."
                        KeyTransferToDesktop.Phase.SENDING -> "Enviando ${transfer.sentBytes / 1024} de ${transfer.totalBytes / 1024} KiB…"
                        KeyTransferToDesktop.Phase.WAITING_RECEIPT -> "Desktop está recibiendo la clave. Puede pedirte la contraseña allí."
                        else -> transfer.message ?: "Envío terminado."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (transfer.active) KryptoButton("Cancelar envío", Icons.Outlined.Close, onClick = { KeyTransferToDesktop.sender?.cancel() })
            }
        }
        items(keys, key = { it.fingerprint }) { summary ->
            val card = summary.asKeyCard()
            val index = keys.indexOf(summary)
            val open = summary.fingerprint in snapshot.openFingerprints
            var menu by remember { mutableStateOf(false) }
            KryptoCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.AccountCircle, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(card.name, style = MaterialTheme.typography.titleMedium)
                        if (card.email.isNotEmpty()) {
                            Text(card.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "…" + summary.fingerprint.takeLast(16).chunked(4).joinToString(" "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column {
                        IconButton(onClick = { menu = true }, enabled = !snapshot.busy) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "Más acciones")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Enviar a Desktop") }, onClick = {
                                menu = false
                                controller.withProtectedKeyForTransfer(authenticate, summary.fingerprint) { fingerprint, key, certificate ->
                                    val sender = KeyTransferToDesktop.sender
                                    if (sender == null) notify("Esta versión no puede enviar claves.")
                                    else sender.start(fingerprint, key, certificate)?.let(notify)
                                }
                            })
                            if (summary.fingerprint != defaultFingerprint) {
                                DropdownMenuItem(text = { Text("Usar para elementos nuevos") }, onClick = {
                                    menu = false
                                    if (controller.setDefaultKey(summary.fingerprint)) {
                                        defaultFingerprint = summary.fingerprint
                                        notify("Los elementos nuevos se cifrarán con esta clave.")
                                    }
                                })
                            }
                            DropdownMenuItem(text = { Text("Contraseña y huella") }, onClick = {
                                menu = false
                                passphraseSettings = summary.fingerprint
                            })
                            DropdownMenuItem(text = { Text("Quitar de este teléfono") }, onClick = {
                                menu = false
                                removing = summary.fingerprint
                            })
                            // OpenPGP editing and revocation exist only for the primary identity.
                            if (index == 0) DropdownMenuItem(text = { Text("Avanzado") }, onClick = {
                                menu = false
                                openAdvanced(summary.fingerprint)
                            })
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    if (summary.fingerprint == defaultFingerprint) StatusChip("Por defecto")
                    StatusChip(if (open) "Desbloqueada" else "Bloqueada")
                    if (passphraseSettings == null && controller.passphrases.usesForVault(summary.fingerprint)) StatusChip("Abre con huella")
                }
                if (!open) KryptoButton("Desbloquear", Icons.Outlined.LockOpen, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), enabled = !snapshot.busy, kind = ButtonKind.Primary, onClick = { unlocking = summary.fingerprint })
            }
        }
        if (keys.isEmpty()) item {
            EmptyState(
                title = "Todavía no hay claves",
                message = "Importa la que usas en Desktop desde un archivo con una sola clave.",
                icon = Icons.Outlined.Key,
                action = EmptyStateAction("Importar clave", Icons.Outlined.FileDownload, primary = true, onClick = { openImport() }),
            )
        } else item {
            ActionRow("Añadir otra clave", Icons.Outlined.FileDownload, "Desde un archivo con una sola clave") { openImport() }
        }
    }

    unlocking?.let { fingerprint ->
        VaultUnlockDialog(controller, authenticate, fingerprint, onDismiss = { unlocking = null },
            title = "Desbloquear esta clave", confirmLabel = "Desbloquear")
    }
    passphraseSettings?.let { fingerprint ->
        KeyPassphraseDialog(fingerprint, controller.passphrases, authenticate, notify, onDismiss = { passphraseSettings = null })
    }
    removing?.let { fingerprint ->
        val wasDefault = defaultFingerprint == fingerprint && keys.size > 1
        ConfirmDialog(
            "¿Quitar esta clave del teléfono?",
            "Se borra la clave privada solo de este teléfono. No se revoca, no se borra de Desktop y tus elementos no se eliminan: " +
                "los cifrados con esta clave dejarán de abrirse aquí hasta que la vuelvas a recibir." +
                if (wasDefault) " Es la clave por defecto: la siguiente pasará a serlo." else "",
            "Quitar de este teléfono",
            onDismiss = { removing = null },
            onConfirm = {
                removing = null
                controller.removeKey(fingerprint, authenticate) { notify("Clave quitada de este teléfono.") }
            },
        )
    }
}
