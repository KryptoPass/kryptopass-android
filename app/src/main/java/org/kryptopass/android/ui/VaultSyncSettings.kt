package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceConnectionStatus
import org.kryptopass.devicecore.DeviceId

/** User-owned Sync preferences for one authorized device; no opt-in occurs on navigation. */
@Composable
internal fun VaultSyncSettings(
    deviceId: DeviceId,
    vaultController: LocalVaultController,
    connection: DeviceConnectionStatus,
    onOpenVault: () -> Unit,
) {
    val context = LocalContext.current
    val gate = LocalUnlockGate.current
    val bridge = remember(context) { VaultSyncBridgeProvider.get(context) }
    val vault by vaultController.state.collectAsState()
    var status by remember { mutableStateOf<VaultSyncStatus?>(null) }
    var statusLoaded by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var retrying by remember { mutableStateOf(false) }
    var confirmResync by remember { mutableStateOf(false) }
    var unlockingKey by remember { mutableStateOf<String?>(null) }
    val activity = remember(context) { context.fragmentActivity() }
    val authenticate: AuthenticateVault = { crypto -> authenticateVault(activity, crypto) }
    LaunchedEffect(vault.openFingerprints, unlockingKey) {
        if (unlockingKey != null && unlockingKey in vault.openFingerprints) unlockingKey = null
    }
    LaunchedEffect(retrying) { if (retrying) { delay(2_000); retrying = false } }
    LaunchedEffect(bridge, deviceId, refreshTick) {
        while (true) {
            bridge?.status(deviceId) { status = it; statusLoaded = true }
            delay(2_000)
        }
    }
    val fingerprint = vault.key?.fingerprint
    val enabled = status?.enabled == true
    val connected = connection == DeviceConnectionStatus.CONNECTED
    KryptoCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                bridge == null -> DeviceStateHeader("No disponible", Icons.Outlined.SyncDisabled, DeviceTone.NEUTRAL)
                // No private key held: Sync is paused, not broken, and resumes once a key is added.
                enabled && fingerprint == null -> {
                    DeviceStateHeader(VaultSyncPhases.PAUSED_NO_KEYS, Icons.Outlined.PauseCircle, DeviceTone.NEUTRAL,
                        "Se reanudará al añadir una clave.")
                    DeviceActionButton("Ir a mi bóveda", Icons.Outlined.Shield, onClick = onOpenVault)
                    ToggleRow("Sincronizar este equipo", checked = true, enabled = !working, onChecked = { checked ->
                        if (!checked) {
                            working = true
                            error = null
                            bridge.disable(deviceId) { done ->
                                working = false
                                if (done == null) error = "No se pudo desactivar. Inténtalo de nuevo."
                                refreshTick++
                            }
                        }
                    })
                }
                fingerprint == null -> {
                    DeviceStateHeader("Falta tu clave", Icons.Outlined.Key, DeviceTone.NEUTRAL,
                        "Recíbela desde tu computadora o impórtala.")
                    DeviceActionButton("Ir a mi bóveda", Icons.Outlined.Shield, onClick = onOpenVault)
                }
                status == null -> {
                    DeviceStateHeader(
                        if (statusLoaded) "No se pudo consultar" else "Consultando estado",
                        if (statusLoaded) Icons.Outlined.SyncProblem else Icons.Outlined.CloudSync,
                        if (statusLoaded) DeviceTone.NEGATIVE else DeviceTone.NEUTRAL,
                        busy = !statusLoaded,
                    )
                    if (statusLoaded) DeviceActionButton("Reintentar", Icons.Outlined.Refresh,
                        onClick = { statusLoaded = false; refreshTick++ })
                }
                enabled -> {
                    val phase = status?.phase.orEmpty()
                    when {
                        working -> DeviceStateHeader("Aplicando cambio", Icons.Outlined.Sync, DeviceTone.ACCENT, busy = true)
                        phase == VaultSyncPhases.PEER_CHANGED -> {
                            DeviceStateHeader(VaultSyncPhases.PEER_CHANGED, Icons.Outlined.SyncProblem, DeviceTone.ACCENT,
                                "Tu bóveda anterior se conserva en este teléfono.")
                            DeviceActionButton("Aceptar y sincronizar", Icons.Outlined.Sync, enabled = !working,
                                primary = true, onClick = {
                                    working = true
                                    error = null
                                    bridge.acceptVaultChange(deviceId) { done ->
                                        working = false
                                        if (done == null) error = "No se pudo aceptar. Inténtalo de nuevo."
                                        refreshTick++
                                    }
                                })
                        }
                        retrying -> DeviceStateHeader("Reintentando…", Icons.Outlined.Sync, DeviceTone.ACCENT, busy = true)
                        !connected -> DeviceStateHeader("Sin conexión con Desktop",
                            Icons.Outlined.CloudOff, DeviceTone.NEUTRAL, "Se reintenta sola al reconectar.")
                        phase == VaultSyncPhases.DESKTOP_NOT_ENABLED -> DeviceStateHeader(
                            "Desktop sin sincronización", Icons.Outlined.Devices, DeviceTone.ACCENT,
                            VaultSyncPhases.DESKTOP_NOT_ENABLED + " Actívala en Desktop: Dispositivos → este teléfono → Sincronización.")
                        phase == VaultSyncPhases.WAITING_RESPONSE || phase == VaultSyncPhases.WAITING_DESKTOP ->
                            DeviceStateHeader(VaultSyncPhases.WAITING_RESPONSE, Icons.Outlined.CloudSync, DeviceTone.NEUTRAL, busy = true)
                        false -> DeviceStateHeader("En pausa", Icons.Outlined.CloudOff, DeviceTone.NEUTRAL,
                            "Se reanudará al conectar este equipo.")
                        phase == "Sincronizada" && vault.busy -> DeviceStateHeader("Actualizando bóveda", Icons.Outlined.CloudDownload,
                            DeviceTone.ACCENT, busy = true)
                        phase == "Sincronizada" -> DeviceStateHeader("Todo al día", Icons.Outlined.CloudDone, DeviceTone.POSITIVE)
                        phase == "Sincronizando…" -> DeviceStateHeader("Sincronizando", Icons.Outlined.CloudSync, DeviceTone.ACCENT, busy = true)
                        phase.startsWith("Activa también") -> DeviceStateHeader("Falta activar en tu PC", Icons.Outlined.Devices, DeviceTone.ACCENT,
                            "Activa Sincronizar bóveda en la computadora.")
                        phase.startsWith("La última ronda falló") -> DeviceStateHeader("Sincronización detenida", Icons.Outlined.SyncProblem, DeviceTone.NEGATIVE,
                            "Puedes reintentar la conexión.")
                        else -> DeviceStateHeader("Esperando al equipo", Icons.Outlined.CloudSync, DeviceTone.NEUTRAL)
                    }
                    ToggleRow("Sincronizar este equipo", checked = true, enabled = !working, onChecked = { checked ->
                        if (!checked) {
                            working = true
                            error = null
                            bridge.disable(deviceId) { done ->
                                working = false
                                if (done == null) error = "No se pudo desactivar. Inténtalo de nuevo."
                                refreshTick++
                            }
                        }
                    })
                    if (phase != "Sincronizada" && phase != "Sincronizando…" && phase != VaultSyncPhases.PEER_CHANGED) {
                        DeviceActionButton("Reintentar", Icons.Outlined.Refresh, enabled = !working && !retrying,
                            tone = DeviceTone.ACCENT, onClick = {
                                retrying = true
                                bridge.retry(deviceId) { refreshTick++ }
                            })
                    }
                    if (phase != VaultSyncPhases.PEER_CHANGED) {
                        DeviceActionButton("Resincronizar", Icons.Outlined.Sync, enabled = !working,
                            onClick = { confirmResync = true })
                        Text("Vuelve a adoptar el vínculo de Desktop y descarga todo de nuevo. Los elementos creados " +
                            "solo en este teléfono se conservan en el ledger anterior, sin borrarse.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                else -> {
                    DeviceStateHeader(if (working) "Activando sincronización" else "Desactivada",
                        if (working) Icons.Outlined.CloudSync else Icons.Outlined.SyncDisabled,
                        if (working) DeviceTone.ACCENT else DeviceTone.NEUTRAL,
                        if (working) null else "Mantén tus cambios actualizados entre ambos equipos.", busy = working)
                    DeviceActionButton("Activar sincronización", Icons.Outlined.Sync,
                        enabled = !working && !vault.busy, primary = true, onClick = {
                          // Locked: ask for the passphrase here, then run the same action once.
                          gate.requestUnlock("Desbloquea la bóveda para activar la sincronización") {
                            working = true
                            error = null
                            bridge.prepare(deviceId, fingerprint) { prepared ->
                                if (prepared == null) {
                                    working = false
                                    error = "No se pudo activar. Comprueba que el equipo sigue vinculado."
                                    return@prepare
                                }
                                val repository = prepared.repository
                                if (repository == null) {
                                    // The computer announces the vault; nothing to attach yet.
                                    bridge.activate(deviceId, fingerprint)
                                    working = false
                                    refreshTick++
                                } else vaultController.attachSyncedRepository(repository) {
                                    bridge.activate(deviceId, fingerprint)
                                    working = false
                                    refreshTick++
                                }
                            }
                          }
                        })
                }
            }
            if (bridge != null && vault.keys.isNotEmpty()) {
                Text("Claves", style = MaterialTheme.typography.titleSmall)
                vault.keys.forEach { summary ->
                    val card = summary.asKeyCard()
                    val open = summary.fingerprint in vault.openFingerprints
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(card.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                (if (card.email.isNotEmpty()) card.email + " · " else "") + "…" + summary.fingerprint.takeLast(16),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        AssistChip(onClick = {}, label = { Text(if (open) "Desbloqueada" else "Bloqueada") })
                        if (!open) TextButton(onClick = { unlockingKey = summary.fingerprint }, enabled = !vault.busy) {
                            Text("Desbloquear")
                        }
                    }
                }
                if (vault.unlocked) {
                    val opened = vault.entries.count { it.unavailableReason == null && !it.isTombstone }
                    val locked = vault.entries.count {
                        it.unavailableReason?.let { reason ->
                            reason.startsWith(SyncedVaultRepository.LOCKED_REASON_PREFIX) ||
                                reason == SyncedVaultRepository.MAYBE_LOCKED_REASON
                        } == true
                    }
                    val foreign = vault.entries.count { it.unavailableReason == SyncedVaultRepository.FOREIGN_KEY_REASON_TEXT }
                    Text("$opened elementos abiertos · $locked bloqueados por una clave · " +
                        "$foreign con claves que este teléfono no tiene", style = MaterialTheme.typography.bodySmall)
                }
            }
            error?.let { message ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp),
                        tint = deviceToneColor(DeviceTone.NEGATIVE))
                    Text(message, color = deviceToneColor(DeviceTone.NEGATIVE), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (confirmResync) {
        ConfirmDialog(
            "¿Resincronizar con Desktop?",
            "Se vuelve a adoptar el vínculo de Desktop y se descarga todo de nuevo. Los elementos creados solo en " +
                "este teléfono se conservan en el ledger anterior, sin borrarse.",
            "Resincronizar",
            onDismiss = { confirmResync = false },
            onConfirm = {
                confirmResync = false
                gate.requestUnlock("Desbloquea la bóveda para volver a sincronizar") {
                    working = true
                    bridge?.resync(deviceId) { done ->
                        working = false
                        if (done == null) error = "No se pudo resincronizar. Inténtalo de nuevo."
                        refreshTick++
                    }
                }
            },
        )
    }
    unlockingKey?.let { fingerprint ->
        UnlockPassphraseDialog(
            importing = false,
            busy = vault.busy,
            error = vault.error,
            title = "Desbloquear esta clave",
            confirmLabel = "Desbloquear",
            onDismiss = { unlockingKey = null },
        ) { passphrase -> vaultController.unlockKey(fingerprint, passphrase, authenticate) }
    }
    LaunchedEffect(vault.error, vault.busy) {
        if (working && !vault.busy && vault.error != null) {
            working = false
            error = vault.error
        }
    }
}
