package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.devicecore.DeviceConnectionStatus

@Composable
internal fun LinkedDeviceDetailScreen(
    device: PreviewDevice?,
    loading: Boolean,
    issue: String?,
    canConnect: Boolean,
    vaultController: LocalVaultController?,
    networkPrivacy: DeviceNetworkPrivacyState?,
    onNetworkPrivacyChange: (DeviceNetworkPrivacySettings) -> Unit,
    onResetAll: () -> Unit,
    onRename: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onCopyFingerprint: () -> Unit,
    onOpenVault: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    var showIdentity by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    PageBody {
        when {
            issue != null -> KryptoCard {
                DeviceStateHeader("No se pudo cargar", Icons.Outlined.ErrorOutline, DeviceTone.NEGATIVE, issue)
            }
            loading -> KryptoCard {
                DeviceStateHeader("Cargando dispositivo", Icons.Outlined.Computer, DeviceTone.NEUTRAL, busy = true)
            }
            device == null -> KryptoCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DeviceStateHeader("Ya no está vinculado", Icons.Outlined.LinkOff, DeviceTone.NEUTRAL)
                    KryptoButton("Volver a dispositivos", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack, kind = ButtonKind.Secondary)
                }
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DeviceComputerIcon()
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(device.name, style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold, color = colors.textPrimary)
                        Text("Computadora vinculada", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    Surface(onClick = onRename, modifier = Modifier.size(48.dp), shape = RoundedCornerShape(12.dp),
                        color = colors.cardBackgroundPressed) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Cambiar nombre", tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp))
                        }
                    }
                }
                SectionTitle("Conexión")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val busy = device.connectionStatus in setOf(DeviceConnectionStatus.CONNECTING,
                            DeviceConnectionStatus.RECONNECTING, DeviceConnectionStatus.CLOSING)
                        DeviceStateHeader(
                            deviceConnectionTitle(device.connectionStatus),
                            deviceConnectionIcon(device.connectionStatus),
                            deviceConnectionTone(device.connectionStatus),
                            subtitle = when (device.connectionStatus) {
                                DeviceConnectionStatus.CONNECTED -> null
                                DeviceConnectionStatus.CONNECTING -> "Verificando el equipo"
                                DeviceConnectionStatus.RECONNECTING -> "Recuperando la conexión"
                                DeviceConnectionStatus.CLOSING -> "Cerrando la conexión"
                                DeviceConnectionStatus.FAILURE -> "Puedes volver a intentarlo"
                                DeviceConnectionStatus.DISCONNECTED -> device.lastConnectedText.takeIf { it.isNotBlank() }
                                    ?.let { "Última conexión: $it" } ?: "La vinculación se conserva"
                            },
                            busy = busy,
                        )
                        when (device.connectionStatus) {
                            DeviceConnectionStatus.DISCONNECTED, DeviceConnectionStatus.FAILURE ->
                                KryptoButton("Conectar", Icons.Outlined.Link, enabled = canConnect, onClick = onConnect, kind = ButtonKind.Primary)
                            DeviceConnectionStatus.CLOSING ->
                                KryptoButton("Desconectando…", Icons.Outlined.LinkOff, enabled = false, onClick = {}, kind = ButtonKind.Secondary)
                            else -> KryptoButton(
                                if (device.connectionStatus == DeviceConnectionStatus.CONNECTED) "Desconectar" else "Detener conexión",
                                Icons.Outlined.LinkOff, onClick = onDisconnect,
                                kind = ButtonKind.Danger,
                            )
                        }
                        Surface(
                            onClick = { showAdvanced = !showAdvanced },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                                stateDescription = if (showAdvanced) "Expandido" else "Contraído"
                            },
                            color = colors.cardBackground,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Avanzado", style = MaterialTheme.typography.labelLarge, color = colors.textSecondary,
                                    modifier = Modifier.weight(1f))
                                Icon(if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                            }
                        }
                        if (showAdvanced) {
                            if (device.connectionStatus == DeviceConnectionStatus.CONNECTED) {
                                Text("Transporte: ${device.connectionPath.ifBlank { "Comprobando…" }}",
                                    style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                if (device.connectionFamily.isNotBlank()) Text("Red: ${device.connectionFamily}",
                                    style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                HorizontalDivider(color = colors.cardBorder)
                            }
                            DevicePrivacyControls(networkPrivacy, onNetworkPrivacyChange)
                            HorizontalDivider(color = colors.cardBorder)
                            Text("Borrar todas las vinculaciones de este teléfono. Tu bóveda y claves se conservan.",
                                style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            KryptoButton("Borrar todas las vinculaciones", Icons.Outlined.DeleteSweep,
                                enabled = canConnect, onClick = onResetAll,
                                kind = ButtonKind.Danger,
                            )
                        }
                    }
                }
                val id = device.rawDeviceId
                if (id != null && vaultController != null) {
                    SectionTitle("Sincronización")
                    VaultSyncSettings(id, vaultController, device.connectionStatus, onOpenVault)
                }
                SectionTitle("Aprobaciones")
                org.kryptopass.android.approval.ApprovalDeviceSettings(device.id)
                SectionTitle("Identidad del dispositivo")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        KryptoButton(if (showIdentity) "Ocultar huella" else "Ver huella del dispositivo",
                            Icons.Outlined.Fingerprint, onClick = { showIdentity = !showIdentity },
                            kind = ButtonKind.Secondary,
                        )
                        if (showIdentity) {
                            Text(device.fingerprint, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                            KryptoButton("Copiar huella", Icons.Outlined.ContentCopy, onClick = onCopyFingerprint, kind = ButtonKind.Secondary)
                        }
                    }
                }
                SectionTitle("Vinculación")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Al olvidarlo tendrás que vincularlo de nuevo. Tu bóveda y claves se conservan.",
                            style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        KryptoButton("Olvidar dispositivo", Icons.Outlined.LinkOff,
                            enabled = canConnect, onClick = onForget,
                            kind = ButtonKind.Danger,
                        )
                    }
                }
            }
        }
    }
}
