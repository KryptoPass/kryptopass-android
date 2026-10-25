package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.kryptopass.devicecore.DeviceConnectionStatus

@Composable
internal fun LinkedDevicesContent(
    devices: List<PreviewDevice>,
    loading: Boolean,
    available: Boolean,
    issue: String?,
    pairing: Boolean,
    onOpen: (PreviewDevice) -> Unit,
    onCancelPairing: () -> Unit,
    onRefresh: () -> Unit,
    scrollState: ScrollState = rememberScrollState(),
) {
    PageBody(scrollState = scrollState) {
        if (pairing) KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DeviceStateHeader("Estableciendo conexión", Icons.Outlined.Link, DeviceTone.ACCENT, busy = true)
                DeviceActionButton("Cancelar", Icons.Outlined.Close, tone = DeviceTone.NEGATIVE, onClick = onCancelPairing)
            }
        }
        when {
            !available -> InfoCard("La vinculación no está disponible en esta versión.", warning = true)
            issue != null -> KryptoCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DeviceStateHeader("No se pudieron cargar", Icons.Outlined.ErrorOutline, DeviceTone.NEGATIVE, issue)
                    DeviceActionButton("Volver a intentar", Icons.Outlined.Refresh, onClick = onRefresh)
                }
            }
            loading -> KryptoCard {
                DeviceStateHeader("Cargando dispositivos", Icons.Outlined.Devices, DeviceTone.NEUTRAL, busy = true)
            }
            devices.isEmpty() -> {
                SectionTitle("Tus dispositivos")
                KryptoCard {
                    DeviceStateHeader("Tu computadora, a un paso", Icons.Outlined.Computer, DeviceTone.ACCENT,
                        "Vincúlala con su código QR para conectar ambas apps.")
                }
            }
            else -> {
                val active = devices.filter { it.connectionStatus in activeConnectionStates }
                val inactive = devices.filterNot { it.connectionStatus in activeConnectionStates }
                if (active.isNotEmpty()) {
                    SectionTitle("En conexión · ${active.size}")
                    active.sortedBy { it.name.lowercase() }.forEach { device -> LinkedDeviceCard(device) { onOpen(device) } }
                }
                if (inactive.isNotEmpty()) {
                    SectionTitle("Sin conexión · ${inactive.size}")
                    inactive.sortedBy { it.name.lowercase() }.forEach { device -> LinkedDeviceCard(device) { onOpen(device) } }
                }
            }
        }
        if (available) Spacer(Modifier.height(72.dp))
    }
}

private val activeConnectionStates = setOf(DeviceConnectionStatus.CONNECTED, DeviceConnectionStatus.CONNECTING,
    DeviceConnectionStatus.RECONNECTING, DeviceConnectionStatus.CLOSING)

@Composable
private fun LinkedDeviceCard(device: PreviewDevice, onClick: () -> Unit) {
    val colors = LocalKryptoColors.current
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
        color = colors.cardBackground, border = BorderStroke(1.dp, colors.cardBorder)) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            DeviceComputerIcon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                LinkedDeviceStatus(device.connectionStatus)
                if (device.connectionStatus != DeviceConnectionStatus.CONNECTED && device.lastConnectedText.isNotBlank()) {
                    Text(device.lastConnectedText, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = colors.textSecondary)
        }
    }
}

@Composable
internal fun DeviceComputerIcon() {
    val colors = LocalKryptoColors.current
    Surface(modifier = Modifier.size(48.dp), shape = RoundedCornerShape(12.dp), color = colors.accent.copy(alpha = 0.12f)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Computer, contentDescription = null, tint = colors.accent, modifier = Modifier.size(26.dp))
        }
    }
}

internal fun deviceConnectionTitle(status: DeviceConnectionStatus): String = when (status) {
    DeviceConnectionStatus.CONNECTED -> "Conectado"
    DeviceConnectionStatus.CONNECTING -> "Conectando…"
    DeviceConnectionStatus.RECONNECTING -> "Reconectando…"
    DeviceConnectionStatus.DISCONNECTED -> "Sin conexión"
    DeviceConnectionStatus.CLOSING -> "Desconectando…"
    DeviceConnectionStatus.FAILURE -> "Conexión interrumpida"
}

internal fun deviceConnectionTone(status: DeviceConnectionStatus): DeviceTone = when (status) {
    DeviceConnectionStatus.CONNECTED -> DeviceTone.POSITIVE
    DeviceConnectionStatus.CONNECTING, DeviceConnectionStatus.RECONNECTING -> DeviceTone.ACCENT
    DeviceConnectionStatus.FAILURE -> DeviceTone.NEGATIVE
    else -> DeviceTone.NEUTRAL
}

internal fun deviceConnectionIcon(status: DeviceConnectionStatus): ImageVector = when (status) {
    DeviceConnectionStatus.CONNECTED -> Icons.Outlined.Link
    DeviceConnectionStatus.CONNECTING, DeviceConnectionStatus.RECONNECTING -> Icons.Outlined.Sync
    DeviceConnectionStatus.FAILURE -> Icons.Outlined.ErrorOutline
    else -> Icons.Outlined.LinkOff
}

@Composable
internal fun LinkedDeviceStatus(status: DeviceConnectionStatus) {
    DeviceStateBadge(deviceConnectionTitle(status), deviceConnectionIcon(status), deviceConnectionTone(status))
}
