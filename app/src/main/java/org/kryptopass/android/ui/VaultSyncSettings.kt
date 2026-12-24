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
import org.kryptopass.android.vault.VaultRepository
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
    var unlockingKey by remember { mutableStateOf<String?>(null) }
    var authorizing by remember { mutableStateOf<List<String>?>(null) }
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
                    KryptoButton("Ir a mi bóveda", Icons.Outlined.Shield, onClick = onOpenVault, kind = ButtonKind.Secondary)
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
                    // Receiving a key from the computer needs a strong biometric; say so instead of leaving it implicit.
                    val strongBiometric = androidx.biometric.BiometricManager.from(context)
                        .canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                        androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
                    DeviceStateHeader("Falta tu clave", Icons.Outlined.Key, DeviceTone.NEUTRAL,
                        if (strongBiometric) "Recíbela desde tu computadora o impórtala."
                        else "Para recibirla desde la computadora, registra una huella en los ajustes de Android. También puedes importarla.")
                    KryptoButton("Ir a mi bóveda", Icons.Outlined.Shield, onClick = onOpenVault, kind = ButtonKind.Secondary)
                }
                status == null -> {
                    DeviceStateHeader(
                        if (statusLoaded) "No se pudo consultar" else "Consultando estado",
                        if (statusLoaded) Icons.Outlined.SyncProblem else Icons.Outlined.CloudSync,
                        if (statusLoaded) DeviceTone.NEGATIVE else DeviceTone.NEUTRAL,
                        busy = !statusLoaded,
                    )
                    if (statusLoaded) KryptoButton("Reintentar", Icons.Outlined.Refresh,
                        onClick = { statusLoaded = false; refreshTick++ },
                        kind = ButtonKind.Secondary,
                    )
                }
                enabled -> {
                    val phase = status?.phase.orEmpty()
                    when {
                        working -> DeviceStateHeader("Aplicando cambio", Icons.Outlined.Sync, DeviceTone.ACCENT, busy = true)
                        phase == VaultSyncPhases.UNAUTHORIZED -> DeviceStateHeader(phase, Icons.Outlined.SyncProblem, DeviceTone.NEGATIVE,
                            if (status?.uncertified.isNullOrEmpty()) "Tu clave revocó su acceso." else null)
                        retrying -> DeviceStateHeader("Reintentando…", Icons.Outlined.Sync, DeviceTone.ACCENT, busy = true)
                        !connected -> DeviceStateHeader("Sin conexión con el dispositivo",
                            Icons.Outlined.CloudOff, DeviceTone.NEUTRAL, "Se reintenta sola al reconectar.")
                        phase == VaultSyncPhases.DESKTOP_NOT_ENABLED -> DeviceStateHeader(
                            "El otro dispositivo no sincroniza", Icons.Outlined.Devices, DeviceTone.ACCENT,
                            VaultSyncPhases.DESKTOP_NOT_ENABLED + " Actívala allí: Dispositivos → este teléfono → Sincronización.")
                        phase == VaultSyncPhases.WAITING_AUTHORIZATION -> DeviceStateHeader(phase, Icons.Outlined.Devices, DeviceTone.ACCENT,
                            "Activa la sincronización allí con la misma clave.")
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
                    val missing = status?.uncertified.orEmpty()
                    if (phase == VaultSyncPhases.UNAUTHORIZED) {
                        if (missing.isNotEmpty()) KryptoButton("Autorizar", Icons.Outlined.Key,
                            enabled = !working && !vault.busy, onClick = { authorizing = missing }, kind = ButtonKind.Primary)
                    } else if (phase != "Sincronizada" && phase != "Sincronizando…") {
                        KryptoButton("Reintentar", Icons.Outlined.Refresh, enabled = !working && !retrying, onClick = {
                                retrying = true
                                bridge.retry(deviceId) { refreshTick++ }
                            },
                                kind = ButtonKind.Secondary,
                            )
                    }
                }
                else -> {
                    DeviceStateHeader(if (working) "Activando sincronización" else "Desactivada",
                        if (working) Icons.Outlined.CloudSync else Icons.Outlined.SyncDisabled,
                        if (working) DeviceTone.ACCENT else DeviceTone.NEUTRAL,
                        if (working) null else "Mantén tus cambios actualizados entre ambos equipos.", busy = working)
                    KryptoButton("Activar sincronización", Icons.Outlined.Sync,
                        enabled = !working && !vault.busy, onClick = {
                          val pending = status?.uncertified.orEmpty()
                          if (pending.size + status?.revoked.orEmpty().size == vault.keys.size && pending.isNotEmpty()) {
                              authorizing = pending
                          }
                          // Locked: ask for the passphrase here, then run the same action once.
                          else gate.requestUnlock("Desbloquea la bóveda para activar la sincronización") {
                            working = true
                            error = null
                            bridge.activate(deviceId)
                            working = false
                            refreshTick++
                          }
                        },
                        kind = ButtonKind.Primary,
                    )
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
                            val standing = when {
                                !enabled -> null
                                summary.fingerprint in status?.revoked.orEmpty() -> "Acceso de este teléfono revocado"
                                summary.fingerprint in status?.uncertified.orEmpty() -> "Este teléfono no está autorizado"
                                summary.fingerprint !in status?.peerKeys.orEmpty() -> "Falta la autorización del otro dispositivo"
                                else -> null
                            }
                            standing?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = deviceToneColor(DeviceTone.NEUTRAL)) }
                        }
                        StatusChip(if (open) "Desbloqueada" else "Bloqueada")
                        if (enabled && summary.fingerprint in status?.uncertified.orEmpty()) {
                            TextButton(onClick = { authorizing = listOf(summary.fingerprint) }, enabled = !vault.busy) { Text("Autorizar") }
                        }
                        if (!open) TextButton(onClick = { unlockingKey = summary.fingerprint }, enabled = !vault.busy) {
                            Text("Desbloquear")
                        }
                    }
                }
                val setAside = status?.setAside ?: 0
                if (setAside > 0) Text(
                    if (setAside == 1) "No se aplicó 1 cambio de este dispositivo: le falta autorización."
                    else "No se aplicaron $setAside cambios de este dispositivo: les falta autorización.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (vault.unlocked) {
                    val opened = vault.entries.count { it.unavailableReason == null }
                    val locked = vault.entries.count {
                        it.unavailableReason?.let { reason ->
                            reason.startsWith(VaultRepository.LOCKED_REASON_PREFIX) ||
                                reason == VaultRepository.MAYBE_LOCKED_REASON
                        } == true
                    }
                    val foreign = vault.entries.count { it.unavailableReason == VaultRepository.FOREIGN_KEY_REASON_TEXT }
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
    authorizing?.let { keys ->
        KeySignatureDialog(vaultController, "Autorizar este teléfono",
            if (keys.size == 1) "Contraseña de la clave …" + keys.single().takeLast(16) else "Contraseña de tu clave",
            "Autorizar", onDismiss = { authorizing = null }) { passphrase ->
            if (bridge == null) passphrase.fill('\u0000')
            else vaultController.certifyDevice(keys, passphrase, authenticate, bridge.authority) {
                authorizing = null
                error = null
                bridge.activate(deviceId)
                refreshTick++
            }
        }
    }
    unlockingKey?.let { fingerprint ->
        VaultUnlockDialog(vaultController, authenticate, fingerprint, onDismiss = { unlockingKey = null },
            title = "Desbloquear esta clave", confirmLabel = "Desbloquear")
    }
    LaunchedEffect(vault.error, vault.busy) {
        if (working && !vault.busy && vault.error != null) {
            working = false
            error = vault.error
        }
    }
}
