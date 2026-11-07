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
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Privacidad de este teléfono", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
        Text("Se aplica a todos tus dispositivos vinculados.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        BackgroundHostingRow()
        if (state == null) {
            Text("No se pudieron leer los ajustes de conexión.", color = colors.textSecondary)
            return@Column
        }
        ToggleRow(
            title = "Exigir VPN para Internet",
            checked = state.settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN,
            subtitle = "Si no se puede comprobar la VPN, la conexión por Internet queda en pausa.",
            onChecked = { required -> onChange(state.settings.copy(mode =
                if (required) DeviceNetworkPrivacyMode.REQUIRE_VPN else DeviceNetworkPrivacyMode.FOLLOW_SYSTEM)) },
        )
        if (state.settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN || state.vpnDetected || state.route == DeviceNetworkRoute.VPN) {
            ToggleRow(
                title = "Permitir también la red local",
                checked = state.settings.allowLanWhenVpnRequired,
                subtitle = "Permite encontrar y conectar equipos cercanos fuera de la VPN.",
                onChecked = { onChange(state.settings.copy(allowLanWhenVpnRequired = it)) },
            )
        }
        Text(if (state.vpnDetected) "VPN detectada" else "Sin VPN detectada",
            style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
        Text(connectionPrivacyMessage(state), style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        if (state.settings.relayOnly) {
            Text("Está activo el modo de solo retransmisión.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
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
    onReset: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    PageBody {
        InlineMessage("Herramientas de desarrollo. Las pruebas sintéticas usan datos separados de tu bóveda.")
        SectionTitle("Recepción de clave sintética")
        KryptoCard {
            Text(when {
                !available -> "Vinculación no disponible."
                availability == null -> "Comprobando el almacén de pruebas…"
                availability.ready -> "Almacén de pruebas preparado."
                else -> availability.reason ?: "Recepción sintética no disponible."
            }, color = colors.textSecondary)
        }
        SectionTitle("Sincronización sintética")
        if (devices.isEmpty()) {
            Text("Vincula un equipo para iniciar una prueba de sincronización.", color = colors.textSecondary)
        } else {
        }
        SectionTitle("Transporte de prueba")
        if (network != null) {
            KryptoCard {
                ToggleRow("Usar solo retransmisión", network.settings.relayOnly,
                    "Prueba explícita de TURN. Bloquea la conexión si no hay retransmisor.", onChecked = onRelayOnly)
                Text("Ruta: ${networkRouteLabel(network.route)}", style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary)
            }
        }
        SectionTitle("Mantenimiento")
        Text("Restablecer la vinculación elimina el perfil y todas las autorizaciones de este teléfono. La bóveda y las claves OpenPGP se conservan.",
            style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        TextButton(onClick = onReset, enabled = available && !busy) {
            Text("Restablecer todas las vinculaciones", color = MaterialTheme.colorScheme.error)
        }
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

private fun connectionPrivacyMessage(state: DeviceNetworkPrivacyState): String {
    if (state.internetAllowed) return if (state.settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN)
        "La conexión por Internet está permitida con la VPN detectada."
    else "La conexión por Internet sigue los ajustes de Android."
    return when (state.blockReason) {
        DeviceNetworkBlockReason.VPN_REQUIRED -> "Activa una VPN para conectar por Internet."
        DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE -> "No se puede comprobar la VPN para esta conexión. Internet permanece en pausa."
        DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE -> "No se pudieron leer tus preferencias. La conexión por Internet queda en pausa."
        DeviceNetworkBlockReason.INTERNET_UNAVAILABLE, DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE -> "No hay una conexión a Internet disponible."
        else -> "No se pudo comprobar la conexión de red. Internet permanece en pausa."
    }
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
