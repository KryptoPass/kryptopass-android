package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun DevicePrivacyControls(
    state: DeviceNetworkPrivacyState?,
    onChange: (DeviceNetworkPrivacySettings) -> Unit,
) {
    val colors = LocalKryptoColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Privacidad de este teléfono", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
        Text("Se aplica a todos tus dispositivos vinculados.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        BackgroundHostingRow()
        LocalNetworkPermissionRow(remember { DeviceBackendBridgeProvider.get(context.applicationContext) })
        if (state == null) {
            Text("No se pudieron leer los ajustes de conexión.", color = colors.textSecondary)
            return@Column
        }
        ToggleRow(
            title = "Solo por VPN",
            checked = state.settings.vpnOnly,
            subtitle = "Internet solo a través de una VPN.",
            onChecked = { onChange(state.settings.copy(vpnOnly = it)) },
        )
        ToggleRow(
            title = "Red local con VPN",
            checked = state.settings.lanWithVpn,
            subtitle = "Con la VPN activa, usar la red local si la VPN lo permite.",
            onChecked = { onChange(state.settings.copy(lanWithVpn = it)) },
        )
        Text(connectionPrivacySummary(state), style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
        if (state.settings.relayOnly) {
            Text("Solo retransmisión (depuración)", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            KryptoButton("Usar conexión automática", Icons.Outlined.Wifi,
                onClick = { onChange(state.settings.copy(relayOnly = false)) },
                kind = ButtonKind.Secondary,
            )
        }
    }
}

@Composable
internal fun DeviceDiagnosticsContent(
    devices: List<PreviewDevice>,
    availability: SyntheticKeyTransferAvailability?,
    network: DeviceNetworkPrivacyState?,
    available: Boolean,
    busy: Boolean,
    onRelayOnly: (Boolean) -> Unit,
    onSasPreview: () -> Unit,
    onReset: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var waitOnly by remember { mutableStateOf(org.kryptopass.android.pairing.DialDebug.waitOnly(context)) }
    PageBody {
        SectionTitle("Conexión")
        KryptoCard {
            Text("Ruta: ${network?.let { networkRouteLabel(it.route) } ?: "No disponible"}",
                style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            ToggleRow("Solo esperar (no llamar)", waitOnly,
                "No reconecta por su cuenta; espera a que el otro equipo llame.") { enabled ->
                if (org.kryptopass.android.pairing.DialDebug.setWaitOnly(context, enabled)) waitOnly = enabled
            }
            if (network != null) {
                ToggleRow("Usar solo retransmisión", network.settings.relayOnly,
                    "Fuerza TURN. Sin retransmisor no conecta.", onChecked = onRelayOnly)
            }
        }
        SectionTitle("Vinculación")
        ActionRow("Verificación de emojis", Icons.Outlined.EmojiEmotions, "Vista de los siete emojis", onClick = onSasPreview)
        SectionTitle("Clave sintética")
        Text(when {
            !available -> "Vinculación no disponible."
            availability == null -> "Comprobando el almacén de pruebas…"
            availability.ready -> "Almacén de pruebas preparado."
            else -> availability.reason ?: "Recepción sintética no disponible."
        }, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        if (devices.isEmpty()) {
            Text("Sin equipos vinculados para sincronizar.", style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary)
        }
        SectionTitle("Mantenimiento")
        TextButton(onClick = onReset, enabled = available && !busy) {
            Text("Restablecer todas las vinculaciones", color = MaterialTheme.colorScheme.error)
        }
        Text("Borra el perfil y las autorizaciones; conserva la bóveda y las claves OpenPGP.",
            style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
    }
}

private fun networkRouteLabel(route: DeviceNetworkRoute): String = when (route) {
    DeviceNetworkRoute.NONE -> "Sin conexión"
    DeviceNetworkRoute.WIFI -> "Wi-Fi"
    DeviceNetworkRoute.MOBILE -> "Datos móviles"
    DeviceNetworkRoute.ETHERNET -> "Ethernet"
    DeviceNetworkRoute.VPN -> "VPN"
    DeviceNetworkRoute.OTHER -> "Otra red"
    DeviceNetworkRoute.UNKNOWN -> "No disponible"
}

/** One line: where Internet goes and whether LAN is on, or the exact reason it is blocked. */
private fun connectionPrivacySummary(state: DeviceNetworkPrivacyState): String {
    val vpn = state.vpnDetected || state.route == DeviceNetworkRoute.VPN
    val internet = if (state.internetAllowed) {
        if (vpn) "Internet por VPN" else "Internet por ${networkRouteLabel(state.route)}"
    } else when (state.blockReason) {
        DeviceNetworkBlockReason.VPN_REQUIRED -> "Internet bloqueado: activa la VPN"
        DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE -> "Internet bloqueado: la VPN no tiene una interfaz utilizable"
        DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE -> "Internet bloqueado: no se pudieron leer los ajustes"
        DeviceNetworkBlockReason.INTERNET_UNAVAILABLE, DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE -> "Sin Internet"
        DeviceNetworkBlockReason.AMBIGUOUS_ROUTE -> "Internet bloqueado: varias redes del mismo tipo"
        else -> "Internet bloqueado: no se pudo leer la red"
    }
    val lan = if (state.lanAllowed) "LAN activa" else "LAN desactivada"
    return "$internet · $lan"
}

/** The choice to keep accepting linked devices with the app closed, behind a visible notification. */
@Composable
private fun BackgroundHostingRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val backend = remember { DeviceBackendBridgeProvider.get(context.applicationContext) }
    var enabled by remember { mutableStateOf(backend.hostsInBackground()) }
    val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Aceptar con la app cerrada", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Tus dispositivos vinculados pueden conectarse. Verás una notificación mientras esté activo.",
                style = MaterialTheme.typography.bodySmall,
                color = LocalKryptoColors.current.textSecondary,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { value ->
                enabled = value
                if (value && android.os.Build.VERSION.SDK_INT >= 33) {
                    askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
                backend.setHostsInBackground(value)
            },
        )
    }
}
