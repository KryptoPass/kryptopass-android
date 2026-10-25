package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.devicecore.DeviceId

/** Enables or disables Sync of the user's vault with one paired Desktop. */
@Composable
fun VaultSyncPanel(deviceId: DeviceId, vaultController: LocalVaultController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val bridge = remember(context) { VaultSyncBridgeProvider.get(context) }
    val vault by vaultController.state.collectAsState()
    var status by remember { mutableStateOf<VaultSyncStatus?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(bridge, deviceId, refreshTick) {
        while (true) {
            bridge?.status(deviceId) { status = it }
            delay(2_000)
        }
    }

    val fingerprint = vault.key?.fingerprint
    val enabled = status?.enabledFingerprint != null
    LaunchedEffect(vault.unlocked, fingerprint != null, enabled, status?.phase) {
        android.util.Log.i("KryptoPassVaultSync", "Panel state unlocked=${vault.unlocked} key=${fingerprint != null} enabled=$enabled phase=${status?.phase}")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sincronizar bóveda") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    bridge == null -> Text("Esta build no puede sincronizar con Desktop.")
                    fingerprint == null -> Text("Primero recibe tu clave desde Desktop o impórtala. Sin ella no se puede abrir la bóveda compartida.")
                    enabled -> {
                        Text("Tu bóveda se sincroniza con este Desktop mientras ambas apps están abiertas y conectadas.")
                        Text("Estado: ${status?.phase.orEmpty()}", style = MaterialTheme.typography.bodyMedium)
                        if (status?.phase != "Sincronizada" && status?.phase != "Sincronizando…") {
                            // Desktop reads its selection when a session starts; a new one picks it up.
                            TextButton(enabled = !working, onClick = {
                                android.util.Log.i("KryptoPassVaultSync", "Reconnect sync pressed")
                                status?.enabledFingerprint?.let { bridge?.activate(deviceId, it) }
                            }) {
                                Text("Reconectar sync")
                            }
                        }
                    }
                    !vault.unlocked -> Text("Desbloquea la bóveda para activar la sincronización. Así se copian primero tus credenciales de este teléfono.")
                    else -> {
                        Text("Las credenciales de este teléfono y las de Desktop cifradas con tu clave se mantendrán iguales en ambos.")
                        Text("Carpetas, iconos y elementos compartidos con otras claves se quedan solo en Desktop.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (bridge != null && fingerprint != null) {
                if (enabled) {
                    TextButton(enabled = !working, onClick = {
                        working = true
                        error = null
                        android.util.Log.i("KryptoPassVaultSync", "Disable pressed")
                        bridge.disable(deviceId) { done ->
                            android.util.Log.i("KryptoPassVaultSync", "Disable result ok=${done != null}")
                            working = false
                            if (done == null) error = "No se pudo desactivar. Inténtalo de nuevo."
                            refreshTick++
                        }
                    }) { Text("Dejar de sincronizar", color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(enabled = !working && vault.unlocked && !vault.busy, onClick = {
                        working = true
                        error = null
                        android.util.Log.i("KryptoPassVaultSync", "Activate pressed")
                        bridge.prepare(deviceId, fingerprint) { repository ->
                            android.util.Log.i("KryptoPassVaultSync", "Prepare result repository=${repository != null}")
                            if (repository == null) {
                                working = false
                                error = "No se pudo activar. Comprueba que el Desktop sigue vinculado."
                                return@prepare
                            }
                            vaultController.attachSyncedRepository(repository) {
                                android.util.Log.i("KryptoPassVaultSync", "Repository attached, activating on the session")
                                bridge.activate(deviceId, fingerprint)
                                working = false
                                refreshTick++
                            }
                        }
                    }) { Text("Activar") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )

    // A failed attach surfaces through the vault state; stop the spinner when it settles.
    LaunchedEffect(vault.error, vault.busy) {
        if (working && !vault.busy && vault.error != null) {
            android.util.Log.w("KryptoPassVaultSync", "Attach failed: ${vault.error}")
            // The opt-in is recorded only after a successful attach, so nothing to undo here.
            working = false
            error = vault.error
        }
    }
}
