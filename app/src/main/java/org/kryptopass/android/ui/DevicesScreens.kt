@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.kryptopass.android.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R
import org.kryptopass.android.BuildConfig
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceConnectionStatus
import org.kryptopass.devicecore.DeviceSnapshot

private const val PREFS_DEVICE_ALIASES = "kp_device_aliases"

private fun getSavedAlias(context: Context, idHex: String): String? = runCatching {
    context.getSharedPreferences(PREFS_DEVICE_ALIASES, Context.MODE_PRIVATE)
        .getString(idHex, null)?.takeIf { it.isNotBlank() }
}.getOrNull()

private fun saveAlias(context: Context, idHex: String, alias: String?): Boolean = runCatching {
    val trimmed = alias?.trim().orEmpty()
    if (trimmed.codePointCount(0, trimmed.length) > 64 || trimmed.toByteArray(Charsets.UTF_8).size > 256 ||
        trimmed.any { it.isISOControl() || it == '\u061c' || it in '\u200e'..'\u200f' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) return@runCatching false
    val edit = context.getSharedPreferences(PREFS_DEVICE_ALIASES, Context.MODE_PRIVATE).edit()
    if (trimmed.isEmpty()) edit.remove(idHex) else edit.putString(idHex, trimmed)
    edit.commit()
}.getOrDefault(false)

private fun DeviceId.toHex(): String = copyBytes().joinToString("") { "%02X".format(it) }

private fun DeviceId.toFormattedFingerprint(): String = toHex().chunked(4).joinToString(" ")

private fun DeviceId.toDefaultName(): String = "Dispositivo " + toHex().take(12)

@Composable
fun DevicesScreen(
    route: UiRoute,
    state: PreviewUiState,
    actions: UiActions,
    vaultController: org.kryptopass.android.vault.LocalVaultController? = null,
) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val backend = remember(context) { DeviceBackendBridgeProvider.get(context) }
    var liveSnapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var backendStatus by remember { mutableStateOf<DeviceBackendStatus?>(null) }
    var networkPrivacyState by remember { mutableStateOf(backend?.networkPrivacyState()) }
    var syntheticTransferAvailability by remember { mutableStateOf<SyntheticKeyTransferAvailability?>(null) }
    var isConnecting by remember { mutableStateOf(false) }

    LaunchedEffect(backend) {
        syntheticTransferAvailability = withContext(Dispatchers.IO) {
            backend?.syntheticKeyTransferAvailability()
        }
    }

    var pendingSasChoices by remember { mutableStateOf<List<SasEmoji>?>(null) }
    var sasDecisionCallback by remember { mutableStateOf<((DeviceSasDecision) -> Unit)?>(null) }

    var selectedDeviceForDetails by remember { mutableStateOf<PreviewDevice?>(null) }
    var syntheticSyncDevice by remember { mutableStateOf<DeviceId?>(null) }
    var vaultSyncDevice by remember { mutableStateOf<DeviceId?>(null) }
    var deviceToDisconnect by remember { mutableStateOf<PreviewDevice?>(null) }
    var deviceToForget by remember { mutableStateOf<PreviewDevice?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var deviceToRename by remember { mutableStateOf<PreviewDevice?>(null) }
    var newAliasInput by remember { mutableStateOf("") }

    var showScanSheet by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    
    var scanRefreshTrigger by remember { mutableIntStateOf(0) }
    var discoveredEndpoints by remember { mutableStateOf<List<DiscoveredDesktop>>(emptyList()) }
    var scanError by remember { mutableStateOf<String?>(null) }

    var showCodeSheet by remember { mutableStateOf(false) }
    var manualInviteCode by remember { mutableStateOf("") }
    var manualLanHost by remember { mutableStateOf("") }
    var isFromQrScan by remember { mutableStateOf(false) }
    var selectedDesktop by remember { mutableStateOf<DiscoveredDesktop?>(null) }
    var invitationPreview by remember { mutableStateOf<DeviceInvitationPreview?>(null) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingAttemptActive by remember { mutableStateOf(false) }

    var aliasUpdateTick by remember { mutableIntStateOf(0) }
    var expectedReconnectDevice by remember { mutableStateOf<DeviceId?>(null) }
    var pendingNetworkAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun showNotice(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val networkPermission = when {
        Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
        Build.VERSION.SDK_INT == 36 -> "android.permission.NEARBY_WIFI_DEVICES"
        else -> null
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingNetworkAction
        pendingNetworkAction = null
        if (granted) action?.invoke() else {
            isConnecting = false
            pairingAttemptActive = false
            pairingError = "Permite el acceso a la red local para conectar."
            if (!showCodeSheet) showNotice("Permite el acceso a la red local para buscar dispositivos.")
        }
    }
    fun withNetwork(requireLanAccess: Boolean = true, action: () -> Unit) {
        if (backend == null) { showNotice("El backend de vinculación está disponible en la versión de pruebas."); return }
        if (!requireLanAccess || networkPermission == null || ContextCompat.checkSelfPermission(context, networkPermission) == PackageManager.PERMISSION_GRANTED) action()
        else { pendingNetworkAction = action; permissionLauncher.launch(networkPermission) }
    }
    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents?.trim()
        if (contents != null) {
            val preview = if (contents.length in 1..4096) backend?.inspectInvitation(contents) else null
            if (preview != null) {
                manualInviteCode = contents
                invitationPreview = preview
                manualLanHost = selectedDesktop?.host ?: preview.host
                isFromQrScan = true
                pairingError = null
            } else {
                manualInviteCode = ""
                invitationPreview = null
                isFromQrScan = false
                pairingError = "El QR no contiene una invitación válida o ya ha caducado."
            }
            showCodeSheet = true
        }
    }
    LaunchedEffect(manualInviteCode) {
        delay(180)
        val preview = if (manualInviteCode.length in 1..4096)
            backend?.inspectInvitation(manualInviteCode.trim()) else null
        invitationPreview = preview
        manualLanHost = selectedDesktop?.host ?: preview?.host.orEmpty()
    }
    fun openManualPairing() {
        expectedReconnectDevice = null
        selectedDesktop = null
        manualLanHost = ""
        manualInviteCode = ""
        invitationPreview = null
        isFromQrScan = false
        pairingError = null
        pairingAttemptActive = false
        showCodeSheet = true
    }
    fun scanQr() {
        if (Build.VERSION.SDK_INT < 24) { showNotice("Utiliza el código manual en esta versión de Android."); return }
        qrLauncher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Escanea el QR de Dispositivos en Desktop")
            .setBeepEnabled(false).setBarcodeImageEnabled(false)
            .setOrientationLocked(true).setCaptureActivity(InvitationQrActivity::class.java))
    }

    // Conectar ciclo de vida con el backend
    DisposableEffect(backend) {
        if (backend == null) return@DisposableEffect onDispose {}
        val lease = backend.attachUi(
            onStatus = { statusMsg ->
                backendStatus = statusMsg
                isConnecting = statusMsg.busy
                if (pairingAttemptActive && !statusMsg.busy && statusMsg.code in pairingFailureCodes) {
                    pairingError = pairingStatusMessage(statusMsg)
                    pairingAttemptActive = false
                }
                if (!statusMsg.busy) {
                    pendingSasChoices = null
                    sasDecisionCallback = null
                }
                if (statusMsg.code in setOf("trusted", "reconnected")) {
                    if (pairingAttemptActive) {
                        showCodeSheet = false
                        manualInviteCode = ""
                        manualLanHost = ""
                        expectedReconnectDevice = null
                        isFromQrScan = false
                        selectedDesktop = null
                        invitationPreview = null
                        pairingError = null
                        pairingAttemptActive = false
                    }
                    showNotice(if (statusMsg.code == "trusted") "Dispositivo vinculado" else "Reconexión verificada")
                } else if (!statusMsg.busy && (statusMsg.code in pairingFailureCodes || statusMsg.code == "closed")) {
                    if (!showCodeSheet) {
                        pairingStatusMessage(statusMsg)?.let(::showNotice)
                    }
                }
            },
            requestSasApproval = { choices, onDecision ->
                pendingSasChoices = choices
                sasDecisionCallback = onDecision
            }
        )
        val sub = backend.observeDevices { snap ->
            liveSnapshot = snap
        }
        backend.refreshProfileState()

        onDispose {
            sub.close()
            lease.close()
        }
    }

    DisposableEffect(backend) {
        if (backend == null) return@DisposableEffect onDispose {}
        val lease = backend.observeNetworkPrivacy { networkPrivacyState = it }
        onDispose { lease.close() }
    }

    fun updateNetworkPrivacy(transform: (DeviceNetworkPrivacySettings) -> DeviceNetworkPrivacySettings) {
        val current = networkPrivacyState?.settings ?: DeviceNetworkPrivacySettings()
        if (backend?.updateNetworkPrivacy(transform(current)) != true) {
            showNotice("No se pudo guardar la política de red.")
        }
    }

    var connectionDetails by remember { mutableStateOf<Map<String, DeviceConnectionDetails>>(emptyMap()) }
    LaunchedEffect(backend, liveSnapshot) {
        while (true) {
            connectionDetails = liveSnapshot?.devices.orEmpty()
                .filter { it.connection.status == DeviceConnectionStatus.CONNECTED }
                .mapNotNull { device ->
                    backend?.connectionDetails(device.deviceId)?.let { device.deviceId.toHex() to it }
                }.toMap()
            delay(1_000)
        }
    }

    // Convertir snapshots reales en dispositivos de UI
    val liveDevices = remember(liveSnapshot, aliasUpdateTick, connectionDetails) {
        liveSnapshot?.devices?.map { authDev ->
            val idHex = authDev.deviceId.toHex()
            val alias = getSavedAlias(context, idHex)
            val name = alias ?: authDev.deviceId.toDefaultName()
            val status = authDev.connection.status
            val lastConn = if (status == DeviceConnectionStatus.CONNECTED) {
                "Conectado ahora"
            } else {
                authDev.lastConnected?.lastConnectedAtEpochMillis?.let { epoch ->
                    if (epoch <= 0L) null
                    else {
                        val diffSec = (System.currentTimeMillis() - epoch) / 1000
                        when {
                            diffSec < 60 -> "Hace un momento"
                            diffSec < 3600 -> "Hace ${diffSec / 60} min"
                            diffSec < 86400 -> "Hace ${diffSec / 3600} h"
                            else -> "Hace ${diffSec / 86400} d"
                        }
                    }
                } ?: ""
            }
            PreviewDevice(
                id = idHex,
                name = name,
                type = DeviceType.DESKTOP_LINUX,
                isTrusted = true,
                connectionStatus = status,
                lastConnectedText = lastConn,
                fingerprint = authDev.deviceId.toFormattedFingerprint(),
                ipAddress = "",
                connectionPath = connectionDetails[idHex]?.transport.orEmpty(),
                connectionFamily = connectionDetails[idHex]?.addressFamily.orEmpty(),
                rawDeviceId = authDev.deviceId,
            )
        }
    }

    val displayDevices = liveDevices.orEmpty()
    LaunchedEffect(showScanSheet, scanRefreshTrigger) {
        if (showScanSheet) { delay(12_000); isScanning = false }
    }

    Box(Modifier.fillMaxSize()) {
        PageBody {
            if (backend == null) InfoCard("Vinculación no disponible en esta versión.", warning = true)
            if (BuildConfig.DEBUG && backend != null) {
                SectionTitle("Transferencia sintética de prueba")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Solo se recibe la clave OpenPGP sintética de prueba en esta build.")
                        val availability = syntheticTransferAvailability
                        Text(
                            when {
                                availability == null -> "Comprobando el almacén protegido…"
                                availability.ready -> "Listo para recibir. La identidad se guardará en un almacén aislado protegido por biometría fuerte."
                                else -> availability.reason ?: "La recepción sintética no está disponible."
                            },
                            color = if (availability?.ready == false) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (isConnecting && pairingAttemptActive && !showCodeSheet) {
                Text("Conectando…")
                TextButton(onClick = { backend?.cancel() }) { Text("Cancelar") }
            }
            if (backend != null && networkPrivacyState != null) {
                SectionTitle("Privacidad de red")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Ruta efectiva: ${networkRouteLabel(networkPrivacyState!!.route)}")
                        Text(if (networkPrivacyState!!.vpnDetected) "VPN detectada" else "VPN no detectada")
                        Text(networkPrivacyStatusLabel(networkPrivacyState!!))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KryptoFilterChip(
                                selected = networkPrivacyState!!.settings.mode == DeviceNetworkPrivacyMode.FOLLOW_SYSTEM,
                                onClick = { updateNetworkPrivacy { it.copy(mode = DeviceNetworkPrivacyMode.FOLLOW_SYSTEM) } },
                                label = "Seguir sistema",
                            )
                            KryptoFilterChip(
                                selected = networkPrivacyState!!.settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN,
                                onClick = { updateNetworkPrivacy { it.copy(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN) } },
                                label = "Exigir VPN",
                            )
                        }
                        if (networkPrivacyState!!.settings.mode == DeviceNetworkPrivacyMode.REQUIRE_VPN ||
                            networkPrivacyState!!.vpnDetected
                        ) {
                            ToggleRow(
                                title = "Permitir conexión por red local",
                                subtitle = "La excepción puede anunciar direcciones de la red local.",
                                checked = networkPrivacyState!!.settings.allowLanWhenVpnRequired,
                                onChecked = { enabled ->
                                    updateNetworkPrivacy { it.copy(allowLanWhenVpnRequired = enabled) }
                                },
                            )
                        }
                        ToggleRow(
                            title = "Usar solo retransmisión",
                            subtitle = "Si TURN no está disponible, la conexión se bloquea.",
                            checked = networkPrivacyState!!.settings.relayOnly,
                            onChecked = { enabled -> updateNetworkPrivacy { it.copy(relayOnly = enabled) } },
                        )
                    }
                }
            }
            SectionTitle("Vincular nuevo dispositivo")
            ActionRow(
                title = "Buscar Desktop en la red", icon = Icons.Outlined.WifiFind,
                subtitle = "Encuentra equipos en tu Wi-Fi",
                onClick = { withNetwork {
                    selectedDesktop = null
                    expectedReconnectDevice = null
                    discoveredEndpoints = emptyList()
                    scanError = null
                    isScanning = true
                    showScanSheet = true
                } },
            )
            ActionRow(title = "Manual y QR", icon = Icons.Outlined.QrCodeScanner,
                subtitle = "Pega un código o escanea el QR de Desktop", onClick = { openManualPairing() })

        // Sección 2: Dispositivos de confianza (en segundo lugar)
        SectionTitle("Dispositivos de confianza (${displayDevices.size})")

        if (displayDevices.isNotEmpty()) {
            Text(
                "La vinculación permite conectar de forma segura. La sincronización de la bóveda aún no está disponible en la app.",
                style = MaterialTheme.typography.bodySmall,
                color = extended.textSecondary,
            )
        }

        if (displayDevices.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = extended.cardBackground,
                border = BorderStroke(1.dp, extended.cardBorder),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Outlined.Devices,
                        contentDescription = null,
                        tint = extended.textSecondary,
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        "No hay dispositivos vinculados",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = extended.textPrimary,
                    )
                    Text(
                        "Añade tu Desktop para empezar.",
                        fontSize = 13.sp,
                        color = extended.textSecondary,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        } else {
            displayDevices.forEach { device ->
                DeviceCard(
                    device = device,
                    isDark = isDark,
                    extended = extended,
                    onTap = { selectedDeviceForDetails = device },
                    onDisconnect = { deviceToDisconnect = device },
                    onReconnect = {
                        val id = device.rawDeviceId
                        if (id == null) {
                            showNotice("No se pudo identificar este dispositivo.")
                        } else withNetwork(requireLanAccess = backend?.reconnectRequiresLanPermission(id) ?: true) {
                            pairingAttemptActive = true
                            pairingError = null
                            if (backend?.reconnectDevice(id) != true) {
                                pairingAttemptActive = false
                                showNotice("No se pudo iniciar la reconexión. Espera a que termine la operación actual y vuelve a intentarlo.")
                            }
                        }
                    },
                )
            }
        }

        TextButton(onClick = { confirmReset = true }, enabled = backend != null && !isConnecting) {
            Text("Reiniciar vinculación", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(88.dp))
    }

    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 24.dp, start = 16.dp, end = 16.dp),
    )
}

    // Modal BottomSheet: Búsqueda de Desktop en la red local
    if (showScanSheet) {
        DisposableEffect(showScanSheet, scanRefreshTrigger) {
            isScanning = true
            scanError = null
            val discovery = backend?.startDiscovery(
                onEndpointsChanged = { endpoints ->
                    discoveredEndpoints = endpoints
                },
                onError = {
                    scanError = "No se pudo buscar en esta red."
                    isScanning = false
                }
            )
            onDispose {
                discovery?.close()
            }
        }

        DiscoveredDesktopsBottomSheet(
            endpoints = discoveredEndpoints,
            isScanning = isScanning,
            error = scanError,
            onRefresh = {
                discoveredEndpoints = emptyList()
                scanError = null
                isScanning = true
                scanRefreshTrigger++
            },
            onSelectEndpoint = { ep ->
                expectedReconnectDevice = null
                selectedDesktop = ep
                manualLanHost = ep.host
                manualInviteCode = ""
                invitationPreview = null
                isFromQrScan = false
                pairingError = null
                showScanSheet = false
                showCodeSheet = true
            },
            onManualInputClick = {
                showScanSheet = false
                openManualPairing()
            },
            onDismissRequest = {
                showScanSheet = false
                isScanning = false
            },
        )
    }

    if (showCodeSheet) {
        val message = if (isConnecting && pairingAttemptActive) pairingStatusMessage(backendStatus) else pairingError
        val changeCode: (String) -> Unit = {
            manualInviteCode = it
            isFromQrScan = false
            pairingError = null
        }
        val connect: () -> Unit = {
            val code = manualInviteCode.trim()
            val internet = code.startsWith("kpnet1:")
            // An auto code carries its own LAN address and falls back to the relay.
            val auto = code.startsWith("kpauto1:")
            val host = if (internet || auto) "" else selectedDesktop?.host.orEmpty()
            withNetwork(requireLanAccess = !internet && !auto) {
                pairingAttemptActive = true
                pairingError = null
                backend?.connect(code, host, expectedReconnectDevice)
            }
        }
        val dismiss: () -> Unit = {
            if (isConnecting && pairingAttemptActive) backend?.cancel()
            showCodeSheet = false
            manualInviteCode = ""
            manualLanHost = ""
            selectedDesktop = null
            expectedReconnectDevice = null
            isFromQrScan = false
            invitationPreview = null
            pairingAttemptActive = false
            pairingError = null
        }
        val desktop = selectedDesktop
        if (desktop != null && invitationPreview?.relayOrigin == null) {
            DiscoveredDevicePairingSheet(desktop, invitationPreview?.reconnect == true, manualInviteCode, isFromQrScan, isConnecting,
                message, changeCode, { scanQr() }, connect, dismiss)
        } else {
            ManualDevicePairingSheet(invitationPreview?.host.orEmpty(), invitationPreview?.relayOrigin,
                expectedReconnectDevice != null || invitationPreview?.reconnect == true,
                manualInviteCode, isFromQrScan, isConnecting, message, changeCode, { scanQr() }, connect, dismiss)
        }
    }

    // Diálogo de Verificación SAS (Short Authentication String) con los 7 Emojis
    pendingSasChoices?.let { choices ->
        AlertDialog(
            onDismissRequest = {
                sasDecisionCallback?.invoke(DeviceSasDecision.CANCEL)
                pendingSasChoices = null
                sasDecisionCallback = null
            },
            shape = RoundedCornerShape(24.dp),
            containerColor = extended.cardBackground,
            icon = {
                Surface(
                    shape = CircleShape,
                    color = extended.accent.copy(alpha = 0.12f),
                    modifier = Modifier.size(52.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = extended.accent,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            },
            title = {
                Text(
                    "Compara los siete emojis",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = extended.textPrimary,
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "Deben coincidir los siete emojis y su orden exacto con la pantalla de Desktop. Confirma también allí:",
                        fontSize = 13.sp,
                        color = extended.textSecondary,
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isDark) Color(0xFF161F30) else Color(0xFFF8FAFC),
                        border = BorderStroke(1.dp, extended.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            choices.forEachIndexed { idx, item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (isDark) Color(0xFF1E293B) else Color(0xFFE2E8F0),
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = "${idx + 1}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = extended.textPrimary,
                                            )
                                        }
                                    }
                                    Text(
                                        text = item.emoji,
                                        fontSize = 24.sp,
                                    )
                                    Text(
                                        text = item.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = extended.textPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        sasDecisionCallback?.invoke(DeviceSasDecision.ACCEPT)
                        pendingSasChoices = null
                        sasDecisionCallback = null
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                ) {
                    Text("Los siete coinciden", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        sasDecisionCallback?.invoke(DeviceSasDecision.REJECT)
                        pendingSasChoices = null
                        sasDecisionCallback = null
                    }) {
                        Text("No coinciden", color = Color(0xFFEF4444))
                    }
                    TextButton(onClick = {
                        sasDecisionCallback?.invoke(DeviceSasDecision.CANCEL)
                        pendingSasChoices = null
                        sasDecisionCallback = null
                    }) {
                        Text("Cancelar", color = extended.textSecondary)
                    }
                }
            },
        )
    }

    if (confirmReset || deviceToForget != null) {
        val forget = deviceToForget
        AlertDialog(
            onDismissRequest = { confirmReset = false; deviceToForget = null },
            title = { Text(if (forget == null) "¿Reiniciar vinculación?" else "¿Olvidar dispositivo?") },
            text = { Text(if (forget == null)
                "Se cerrará la conexión y se borrarán la identidad de este dispositivo, sus autorizaciones y nombres locales. Para vincular de nuevo deberás comparar otro SAS en ambos equipos. La bóveda y OpenPGP no se borran."
                else "Se cerrará la conexión y se eliminarán la autorización y el nombre local de «${forget.name}» en este teléfono. También olvida el teléfono en Desktop antes de volver a emparejarlos. La bóveda y OpenPGP se conservan.") },
            confirmButton = { TextButton(onClick = {
                sasDecisionCallback?.invoke(DeviceSasDecision.CANCEL)
                pendingSasChoices = null; sasDecisionCallback = null
                showCodeSheet = false; showScanSheet = false
                manualInviteCode = ""; manualLanHost = ""; expectedReconnectDevice = null
                if (forget == null) backend?.resetProfile() else forget.rawDeviceId?.let { backend?.forgetDevice(it) }
                aliasUpdateTick++
                selectedDeviceForDetails = null
                confirmReset = false; deviceToForget = null
            }) { Text(if (forget == null) "Reiniciar vinculación" else "Olvidar", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmReset = false; deviceToForget = null }) { Text("Cancelar") } },
        )
    }

    // Modal: Detalle del dispositivo (con opción de editar alias local y copiar huella)
    selectedDeviceForDetails?.let { selected ->
        val device = displayDevices.firstOrNull { it.id == selected.id } ?: selected.copy(connectionStatus = DeviceConnectionStatus.DISCONNECTED, connectionPath = "", connectionFamily = "")
        AlertDialog(
            onDismissRequest = { selectedDeviceForDetails = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = extended.cardBackground,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = device.name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = extended.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(
                        onClick = {
                            newAliasInput = getSavedAlias(context, device.id).orEmpty()
                            deviceToRename = device
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "Editar nombre",
                            tint = extended.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Información del equipo y claves criptográficas autenticadas.",
                        fontSize = 13.sp,
                        color = extended.textSecondary,
                    )

                    // Estado
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Estado de conexión:", fontSize = 13.sp, color = extended.textSecondary)
                        StatusPill(status = device.connectionStatus, isDark = isDark)
                    }

                    // Confianza
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Confianza:", fontSize = 13.sp, color = extended.textSecondary)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isDark) Color(0xFF14532D).copy(alpha = 0.5f) else Color(0xFFDCFCE7),
                            border = BorderStroke(0.5.dp, Color(0xFF22C55E)),
                        ) {
                            Text(
                                "✓ Autorizado",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }

                    // Canal Noise
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Protocolo seguro:", fontSize = 13.sp, color = extended.textSecondary)
                        Text(
                            "Noise XX (AES-GCM)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                    }

                    // Dirección de red
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Transporte:", fontSize = 13.sp, color = extended.textSecondary)
                        Text(
                            if (device.connectionStatus == DeviceConnectionStatus.CONNECTED) device.connectionPath.ifEmpty { "Comprobando…" } else "Sin conexión",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                            color = extended.textPrimary,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Red:", fontSize = 13.sp, color = extended.textSecondary)
                        Text(
                            if (device.connectionStatus == DeviceConnectionStatus.CONNECTED) device.connectionFamily.ifEmpty { "—" } else "—",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                    }

                    if (BuildConfig.DEBUG && device.rawDeviceId != null && vaultController != null) {
                        TextButton(onClick = {
                            vaultSyncDevice = device.rawDeviceId
                            selectedDeviceForDetails = null
                        }) { Text("Sincronizar mi bóveda") }
                    }
                    if (BuildConfig.DEBUG && device.rawDeviceId != null) {
                        TextButton(onClick = {
                            syntheticSyncDevice = device.rawDeviceId
                            selectedDeviceForDetails = null
                        }) { Text("Probar sincronización") }
                    }

                    // Huella de dispositivo
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Huella de clave de identidad:", fontSize = 13.sp, color = extended.textSecondary)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    device.fingerprint,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = extended.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(device.fingerprint)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.ContentCopy,
                                        contentDescription = "Copiar huella",
                                        tint = extended.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToForget = device }, enabled = !isConnecting) {
                    Text("Olvidar dispositivo", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedDeviceForDetails = null }) {
                    Text("Cerrar", color = extended.accent)
                }
            },
        )
    }

    syntheticSyncDevice?.let { deviceId ->
        SyntheticSyncPanel(deviceId) { syntheticSyncDevice = null }
    }
    val controller = vaultController
    vaultSyncDevice?.let { deviceId ->
        if (controller != null) VaultSyncPanel(deviceId, controller) { vaultSyncDevice = null }
    }

    // Modal para renombrar alias local del dispositivo
    deviceToRename?.let { dev ->
        AlertDialog(
            onDismissRequest = { deviceToRename = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = extended.cardBackground,
            icon = {
                Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null, tint = extended.accent)
            },
            title = { Text("Nombre de este equipo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Asigna un alias local para identificar este dispositivo (ej: «PC de casa», «Laptop trabajo»). Solo se almacena localmente en este teléfono.",
                        fontSize = 13.sp,
                        color = extended.textSecondary,
                    )
                    OutlinedTextField(
                        value = newAliasInput,
                        onValueChange = { newAliasInput = it },
                        label = { Text("Alias local") },
                        placeholder = { Text("Dispositivo ${dev.id.take(8)}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (saveAlias(context, dev.id, newAliasInput)) {
                            aliasUpdateTick++
                            deviceToRename = null
                            selectedDeviceForDetails = null
                        } else showNotice("No se guardó el nombre. Usa hasta 64 caracteres/256 bytes sin controles.")
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = extended.accent),
                ) {
                    Text("Guardar", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToRename = null }) {
                    Text("Cancelar", color = extended.textSecondary)
                }
            },
        )
    }

    // Confirmación de desconexión
    deviceToDisconnect?.let { device ->
        val recovering = device.connectionStatus == DeviceConnectionStatus.RECONNECTING
        AlertDialog(
            onDismissRequest = { deviceToDisconnect = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = extended.cardBackground,
            icon = {
                Icon(
                    Icons.Outlined.LinkOff,
                    contentDescription = null,
                    tint = Color(0xFFEF4444),
                    modifier = Modifier.size(32.dp),
                )
            },
            title = { Text(if (recovering) "¿Detener reconexión?" else "¿Desconectar sesión?") },
            text = {
                Text(
                    "Se detendrá la conexión con «${device.name}». Pulsa Reconectar cuando quieras volver a conectarlo.",
                    fontSize = 14.sp,
                    color = extended.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        device.rawDeviceId?.let { id ->
                            if (backend?.disconnectDevice(id) != true) {
                                showNotice("Este dispositivo ya no tiene una conexión pendiente o activa.")
                            } else {
                                showNotice(if (recovering) "Deteniendo reconexión…" else "Desconectando…")
                            }
                        }
                        deviceToDisconnect = null
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                ) {
                    Text("Desconectar", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToDisconnect = null }) {
                    Text("Cancelar", color = extended.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun DiscoveredDesktopsBottomSheet(
    endpoints: List<DiscoveredDesktop>,
    isScanning: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onSelectEndpoint: (DiscoveredDesktop) -> Unit,
    onManualInputClick: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = extended.cardBackground,
        dragHandle = {
            Surface(
                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp).size(width = 36.dp, height = 4.dp),
                shape = RoundedCornerShape(2.dp),
                color = extended.cardBorder,
            ) {}
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Desktop en red local",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = extended.textPrimary,
                    )
                    Text(
                        text = "Dispositivos disponibles en tu Wi-Fi",
                        style = MaterialTheme.typography.bodySmall,
                        color = extended.textSecondary,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Actualizar", tint = extended.textSecondary)
                    }
                    IconButton(onClick = onDismissRequest) {
                        Icon(Icons.Outlined.Close, contentDescription = "Cerrar", tint = extended.textSecondary)
                    }
                }
            }

            // Lista de endpoints encontrados
            if (endpoints.isNotEmpty()) {
                Text(
                    text = "Equipos disponibles (${endpoints.size}):",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.textPrimary,
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    endpoints.forEach { ep ->
                        Surface(
                            onClick = { onSelectEndpoint(ep) },
                            shape = RoundedCornerShape(16.dp),
                            color = extended.cardBackground,
                            border = BorderStroke(1.dp, extended.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9),
                                    border = BorderStroke(1.dp, extended.cardBorder),
                                    modifier = Modifier.size(46.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Outlined.Computer,
                                            contentDescription = null,
                                            tint = extended.accent,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }

                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = ep.serviceName.ifBlank { "KryptoPass Desktop" },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = extended.textPrimary,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isDark) Color(0xFF14532D).copy(alpha = 0.35f) else Color(0xFFDCFCE7),
                                        ) {
                                            Text(
                                                text = "Disponible",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            text = "${ep.host}:${ep.port}",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = extended.textSecondary,
                                        )
                                    }
                                }

                                Surface(
                                    shape = CircleShape,
                                    color = extended.accent,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.AutoMirrored.Outlined.ArrowForward,
                                            contentDescription = "Conectar",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Estado cuando aún no encuentra
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = extended.cardBackground,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Devices,
                            contentDescription = null,
                            tint = extended.textSecondary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "Esperando señal de Desktop…",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                        Text(
                            text = "Verifica que tu teléfono y la computadora estén conectados a la misma red Wi-Fi.",
                            fontSize = 12.sp,
                            color = extended.textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }

            // Opción alternativa: ingresar código
            OutlinedButton(
                onClick = onManualInputClick,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, extended.cardBorder),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = extended.textPrimary),
            ) {
                Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp), tint = extended.accent)
                Spacer(Modifier.width(8.dp))
                Text("Manual y QR", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private val pairingFailureCodes = setOf("profile_error", "trust_error", "failed", "invalid_code",
    "wrong_device", "needs_pairing", "expired", "rejected", "timed_out", "connection_error", "turn_unavailable")

private fun pairingStatusMessage(status: DeviceBackendStatus?): String? = when (status?.code) {
    "connecting", "handshake", "verifying_identity", "loading_profile" -> "Conectando…"
    "awaiting_sas" -> "Compara los emojis en ambos dispositivos."
    "confirming", "saving_trust" -> "Confirmando…"
    "closing" -> "Desconectando…"
    "maintenance" -> "Eliminando datos de vinculación…"
    "profile_error", "trust_error" -> "No se pudo acceder a la vinculación guardada. Inténtalo de nuevo."
    "needs_pairing" -> "No hay una vinculación guardada con este Desktop. En Desktop pulsa «Vincular dispositivo» y escanea el nuevo QR."
    "wrong_device" -> "El código no corresponde a este dispositivo."
    "failed" -> "La conexión no superó la verificación. Si cambió la vinculación, vuelve a vincular los dispositivos."
    "invalid_code" -> "Revisa el código o escanea el QR de Desktop."
    "expired" -> "La invitación caducó. Usa una nueva de Desktop."
    "rejected" -> "Vinculación rechazada."
    "timed_out" -> "Se agotó el tiempo de conexión. Comprueba la red y vuelve a intentarlo."
    "turn_unavailable" -> "No se pudo usar TURN. Revisa el servicio de retransmisión en Opciones de conexión."
    "connection_error" -> "No se pudo conectar con Desktop. Comprueba su conexión y vuelve a intentarlo."
    else -> null
}

@Composable
private fun DiscoveredDevicePairingSheet(
    desktop: DiscoveredDesktop, reconnect: Boolean, code: String, fromQr: Boolean, busy: Boolean,
    message: String?, onCodeChange: (String) -> Unit, onScanQr: () -> Unit,
    onPair: () -> Unit, onDismiss: () -> Unit,
) {
    PairingSheetFrame("Vincular con Desktop", onDismiss) {
        PairingDestination(desktop.serviceName.ifBlank { "Desktop" }, desktop.host)
        InvitationInput(code, fromQr, busy, onCodeChange, onScanQr)
        PairingSubmit(code, busy, message, if (reconnect) "Reconectar" else "Emparejar", onPair)
    }
}

@Composable
private fun ManualDevicePairingSheet(
    host: String, relayOrigin: String?, reconnect: Boolean, code: String, fromQr: Boolean, busy: Boolean,
    message: String?, onCodeChange: (String) -> Unit, onScanQr: () -> Unit,
    onPair: () -> Unit, onDismiss: () -> Unit,
) {
    PairingSheetFrame(if (reconnect) "Reconectar con Desktop" else "Manual y QR", onDismiss) {
        InvitationInput(code, fromQr, busy, onCodeChange, onScanQr)
        // An auto code tries the LAN address first and falls back to the relay.
        if (host.isNotBlank()) PairingDestination(if (relayOrigin.isNullOrBlank()) "Desktop" else "Red local", host)
        if (!relayOrigin.isNullOrBlank()) PairingDestination(
            if (host.isNotBlank()) "Si no hay red local: Internet" else "Señalización por Internet", relayOrigin)
        PairingSubmit(code, busy, message, if (reconnect) "Reconectar" else "Emparejar", onPair)
    }
}

@Composable
private fun PairingSheetFrame(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalKryptoColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.cardBackground,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = colors.textPrimary, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "Cerrar") }
            }
            content()
        }
    }
}

@Composable
private fun PairingDestination(name: String, host: String) {
    val colors = LocalKryptoColors.current
    Surface(shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, colors.cardBorder),
        color = colors.cardBackground, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Computer, contentDescription = null, tint = colors.accent)
            Column(Modifier.weight(1f)) {
                Text(name.filterNot { it.isISOControl() }.take(64), fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(host, fontFamily = FontFamily.Monospace, color = colors.textSecondary)
            }
        }
    }
}

@Composable
private fun InvitationInput(code: String, fromQr: Boolean, busy: Boolean,
    onCodeChange: (String) -> Unit, onScanQr: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    if (fromQr && code.isNotBlank()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("QR leído", modifier = Modifier.weight(1f).padding(start = 8.dp))
            TextButton(onClick = { onCodeChange("") }, enabled = !busy) { Text("Cambiar") }
        }
    } else {
        OutlinedTextField(value = code, enabled = !busy, singleLine = true,
            onValueChange = { if (it.length <= 4096) onCodeChange(it) },
            label = { Text("Código de invitación") },
            placeholder = { Text("Pega el código de Desktop") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                IconButton(onClick = {
                    val pasted = clipboard.getText()?.text?.trim().orEmpty()
                    if (pasted.length <= 4096) onCodeChange(pasted)
                }, enabled = !busy) { Icon(Icons.Outlined.ContentPaste, contentDescription = "Pegar código") }
            })
    }
    OutlinedButton(onClick = onScanQr, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Escanear QR")
    }
}

@Composable
private fun PairingSubmit(code: String, busy: Boolean, message: String?, label: String, onPair: () -> Unit) {
    if (!message.isNullOrBlank()) Text(message, style = MaterialTheme.typography.bodyMedium,
        color = if (busy) LocalKryptoColors.current.textSecondary else MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    PrimaryButton(label = if (busy) "Conectando…" else label, icon = if (busy) null else Icons.Outlined.Link,
        enabled = code.isNotBlank() && !busy, onClick = onPair)
}

@Composable
private fun DeviceCard(
    device: PreviewDevice,
    isDark: Boolean,
    extended: KryptoExtendedColors,
    onTap: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
) {
    val isConnected = device.connectionStatus == DeviceConnectionStatus.CONNECTED
    val sessionPresent = device.connectionStatus in setOf(DeviceConnectionStatus.CONNECTED,
        DeviceConnectionStatus.CONNECTING, DeviceConnectionStatus.RECONNECTING, DeviceConnectionStatus.CLOSING)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = extended.cardBackground,
        border = BorderStroke(1.dp, if (isConnected) Color(0xFF22C55E).copy(alpha = 0.35f) else extended.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Nombre del equipo y flecha de detalles
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = device.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Outlined.ChevronRight,
                    contentDescription = "Ver detalles",
                    tint = extended.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Badges de Autorización y Estado de conexión
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Badge de confianza
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (isDark) Color(0xFF14532D).copy(alpha = 0.35f) else Color(0xFFDCFCE7),
                    border = BorderStroke(0.5.dp, Color(0xFF22C55E).copy(alpha = 0.40f)),
                ) {
                    Text(
                        "✓ Autorizado",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }

                // Badge de estado de conexión
                StatusPill(status = device.connectionStatus, isDark = isDark)
            }

            if (isConnected) {
                Text(
                    text = "Transporte: ${device.connectionPath.ifEmpty { "Comprobando…" }}",
                    fontSize = 12.sp,
                    color = extended.textSecondary,
                )
                Text(
                    text = "Red: ${device.connectionFamily.ifEmpty { "—" }}",
                    fontSize = 12.sp,
                    color = extended.textSecondary,
                )
            }

            // Fila inferior: Última conexión (si existe) y Acción rápida alineada
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (device.lastConnectedText.isNotBlank()) {
                    Text(
                        text = device.lastConnectedText,
                        fontSize = 12.sp,
                        color = extended.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }

                // Botón de Reconectar / Desconectar
                if (sessionPresent) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9),
                        border = BorderStroke(1.dp, extended.cardBorder),
                        modifier = Modifier.clickable(onClick = onDisconnect),
                    ) {
                        Text(
                            text = if (device.connectionStatus == DeviceConnectionStatus.RECONNECTING) "Detener reconexión" else "Desconectar",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEF4444),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9),
                        border = BorderStroke(1.dp, extended.cardBorder),
                        modifier = Modifier.clickable(onClick = onReconnect),
                    ) {
                        Text(
                            text = "Reconectar",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = extended.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: DeviceConnectionStatus, isDark: Boolean) {
    val (label, bg, border, text) = when (status) {
        DeviceConnectionStatus.CONNECTED -> Quad(
            "● Conectado",
            if (isDark) Color(0xFF14532D).copy(alpha = 0.50f) else Color(0xFFDCFCE7),
            Color(0xFF22C55E),
            if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D),
        )
        DeviceConnectionStatus.CONNECTING -> Quad(
            "◌ Conectando…",
            if (isDark) Color(0xFF1E3A8A).copy(alpha = 0.50f) else Color(0xFFDBEAFE),
            Color(0xFF3B82F6),
            if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8),
        )
        DeviceConnectionStatus.RECONNECTING -> Quad(
            "◌ Reconectando…",
            if (isDark) Color(0xFF1E3A8A).copy(alpha = 0.50f) else Color(0xFFDBEAFE),
            Color(0xFF3B82F6),
            if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8),
        )
        DeviceConnectionStatus.DISCONNECTED -> Quad(
            "○ Desconectado",
            if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9),
            Color(0xFF94A3B8),
            if (isDark) Color(0xFFCBD5E1) else Color(0xFF64748B),
        )
        DeviceConnectionStatus.CLOSING -> Quad(
            "Cerrando…",
            if (isDark) Color(0xFF78350F).copy(alpha = 0.50f) else Color(0xFFFEF3C7),
            Color(0xFFF59E0B),
            if (isDark) Color(0xFFFCD34D) else Color(0xFFB45309),
        )
        DeviceConnectionStatus.FAILURE -> Quad(
            "✕ Error",
            if (isDark) Color(0xFF7F1D1D).copy(alpha = 0.50f) else Color(0xFFFEE2E2),
            Color(0xFFEF4444),
            if (isDark) Color(0xFFFCA5A5) else Color(0xFFB91C1C),
        )
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        border = BorderStroke(0.5.dp, border),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = text,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

private fun networkRouteLabel(route: DeviceNetworkRoute): String = when (route) {
    DeviceNetworkRoute.NONE -> "Sin ruta"
    DeviceNetworkRoute.WIFI -> "Wi-Fi"
    DeviceNetworkRoute.MOBILE -> "Datos móviles"
    DeviceNetworkRoute.ETHERNET -> "Ethernet"
    DeviceNetworkRoute.VPN -> "VPN"
    DeviceNetworkRoute.OTHER -> "Otra red"
    DeviceNetworkRoute.UNKNOWN -> "No verificable"
}

private fun networkPrivacyStatusLabel(state: DeviceNetworkPrivacyState): String {
    if (state.internetAllowed) {
        return if (state.settings.relayOnly) {
            "Internet permitido por la ruta del sistema; solo TURN."
        } else {
            "Internet permitido por la ruta predeterminada del sistema."
        }
    }
    return when (state.blockReason) {
        DeviceNetworkBlockReason.NONE -> "Conexión por Internet bloqueada por la política actual."
        DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE -> "Conexión por Internet bloqueada: ruta predeterminada no disponible."
        DeviceNetworkBlockReason.INTERNET_UNAVAILABLE -> "Conexión por Internet bloqueada: la ruta no tiene acceso a Internet."
        DeviceNetworkBlockReason.VPN_REQUIRED -> "Conexión por Internet bloqueada: activa una VPN."
        DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE ->
            "Conexión por Internet bloqueada: Android no permite verificar la cobertura de red de WebRTC."
        DeviceNetworkBlockReason.AMBIGUOUS_ROUTE -> "Conexión por Internet bloqueada: ruta de red ambigua."
        DeviceNetworkBlockReason.NETWORK_INVENTORY_UNAVAILABLE -> "Conexión por Internet bloqueada: inventario de red no disponible."
        DeviceNetworkBlockReason.SETTINGS_STORAGE_UNAVAILABLE -> "Conexión por Internet bloqueada: no se pudo leer la política guardada."
    }
}
