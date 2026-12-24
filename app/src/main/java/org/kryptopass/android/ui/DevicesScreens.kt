@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.kryptopass.android.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.R
import org.kryptopass.android.BuildConfig
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceConnectionStatus
import org.kryptopass.devicecore.DeviceSnapshot

private const val PREFS_DEVICE_ALIASES = "kp_device_aliases"

internal fun getSavedAlias(context: Context, idHex: String): String? = runCatching {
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
    actions: UiActions,
    vaultController: org.kryptopass.android.vault.LocalVaultController? = null,
    listScroll: ScrollState = rememberScrollState(),
) {
    val extended = LocalKryptoColors.current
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

    LaunchedEffect(backend, route.page) {
        if (route.page != Page.DEVICE_DIAGNOSTICS || !BuildConfig.DEBUG) return@LaunchedEffect
        syntheticTransferAvailability = withContext(Dispatchers.IO) {
            backend?.syntheticKeyTransferAvailability()
        }
    }

    var pendingSasChoices by remember { mutableStateOf<List<SasEmoji>?>(null) }
    var sasDecisionCallback by remember { mutableStateOf<((DeviceSasDecision) -> Unit)?>(null) }

    var deviceToDisconnect by remember { mutableStateOf<PreviewDevice?>(null) }
    var deviceToForget by remember { mutableStateOf<PreviewDevice?>(null) }
    var deviceToRevoke by remember { mutableStateOf<PreviewDevice?>(null) }
    var revokeAccess by remember { mutableStateOf(false) }
    var canRevoke by remember { mutableStateOf(false) }
    val vaultSync = remember(context) { VaultSyncBridgeProvider.get(context) }
    LaunchedEffect(deviceToForget) {
        revokeAccess = false
        canRevoke = false
        val asked = deviceToForget
        val id = asked?.rawDeviceId
        if (id != null && vaultController != null) vaultSync.status(id) { status ->
            if (deviceToForget === asked) canRevoke = !status?.peerKeys.isNullOrEmpty()
        }
    }
    var confirmReset by remember { mutableStateOf(false) }
    var deviceToRename by remember { mutableStateOf<PreviewDevice?>(null) }
    var newAliasInput by remember { mutableStateOf("") }

    // One invitation at a time: its handle cancels only it, and its state drives the sheet.
    var hostInvitation by remember { mutableStateOf<HostInvitation?>(null) }
    var hostInvitationState by remember { mutableStateOf<HostInvitationState?>(null) }
    DisposableEffect(Unit) { onDispose { hostInvitation?.cancel() } }
    var showCodeSheet by remember { mutableStateOf(false) }
    var manualInviteCode by remember { mutableStateOf("") }
    var isFromQrScan by remember { mutableStateOf(false) }
    var invitationPreview by remember { mutableStateOf<DeviceInvitationPreview?>(null) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingAttemptActive by remember { mutableStateOf(false) }

    var aliasUpdateTick by remember { mutableIntStateOf(0) }
    var expectedReconnectDevice by remember { mutableStateOf<DeviceId?>(null) }

    fun showNotice(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val localNetwork = rememberLocalNetworkAccess()
    val localNetworkMissing = s(R.string.local_network_missing)
    val scanPrompt = s(R.string.pair_scan_prompt)
    val localNetworkSettings = s(R.string.local_network_settings)
    /** Runs [action] once the local network is settled; [hasOtherRoute] lets it run without it. */
    fun withNetwork(origin: String, hasOtherRoute: Boolean = false, action: () -> Unit) {
        if (backend == null) { showNotice("La vinculación no está disponible en esta versión."); return }
        localNetwork.request(origin, optional = hasOtherRoute) { granted ->
            if (granted || hasOtherRoute) { action(); return@request }
            pairingAttemptActive = false
            pairingError = localNetworkMissing
            if (!showCodeSheet) scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val result = snackbarHostState.showSnackbar(localNetworkMissing, if (localNetwork.blocked) localNetworkSettings else null)
                if (result == SnackbarResult.ActionPerformed) localNetwork.openSettings()
            }
        }
    }
    fun connectWith(code: String) {
        // The code carries its own addresses, and its relay when it has one.
        withNetwork("pairing", hasOtherRoute = backend?.inspectInvitation(code)?.relayOrigin != null) {
            pairingAttemptActive = true
            pairingError = null
            backend?.connect(code, expectedReconnectDevice)
        }
    }
    fun startHostInvitation() {
        hostInvitation?.cancel()
        hostInvitationState = HostInvitationState.Preparing
        var handle: HostInvitation? = null
        handle = backend?.inviteDevice { state ->
            // States of an invitation the user already closed or replaced are ignored.
            if (hostInvitation !== handle) return@inviteDevice
            hostInvitationState = state
            if (state.terminal) hostInvitation = null
            when (state) {
                HostInvitationState.Paired -> { hostInvitationState = null; showNotice("Dispositivo vinculado.") }
                HostInvitationState.Cancelled -> hostInvitationState = null
                else -> Unit
            }
        }
        hostInvitation = handle
        if (handle == null) hostInvitationState = null
    }
    fun openManualPairing() {
        expectedReconnectDevice = null
        manualInviteCode = ""
        invitationPreview = null
        isFromQrScan = false
        pairingError = null
        pairingAttemptActive = false
        showCodeSheet = true
    }
    val qrLauncher = rememberLauncherForActivityResult(InvitationQrActivity.Scan()) { result ->
        when (result) {
            InvitationQrActivity.ScanResult.EnterCode -> openManualPairing()
            InvitationQrActivity.ScanResult.ShowMine ->
                withNetwork("host_invitation", hasOtherRoute = true) { startHostInvitation() }
            else -> Unit
        }
        val contents = (result as? InvitationQrActivity.ScanResult.Code)?.text?.trim()
        if (contents != null) {
            val preview = if (contents.length in 1..4096) backend?.inspectInvitation(contents) else null
            if (preview != null) {
                manualInviteCode = contents
                invitationPreview = preview
                isFromQrScan = true
                pairingError = null
            } else {
                manualInviteCode = ""
                invitationPreview = null
                isFromQrScan = false
                pairingError = "El QR no contiene una invitación válida o ya ha caducado."
            }
            showCodeSheet = true
            // Scanning is the decision to pair; the emojis still have to match on both sides.
            if (preview != null) connectWith(contents)
        }
    }
    LaunchedEffect(manualInviteCode) {
        delay(180)
        val preview = if (manualInviteCode.length in 1..4096)
            backend?.inspectInvitation(manualInviteCode.trim()) else null
        invitationPreview = preview
    }
    fun scanQr() {
        qrLauncher.launch(scanPrompt)
    }

    // Conectar ciclo de vida con el backend
    DisposableEffect(backend) {
        if (backend == null) return@DisposableEffect onDispose {}
        val lease = backend.attachUi(
            onStatus = { statusMsg ->
                val userRequestedConnection = pairingAttemptActive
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
                        expectedReconnectDevice = null
                        isFromQrScan = false
                        invitationPreview = null
                        pairingError = null
                        pairingAttemptActive = false
                    }
                    if (userRequestedConnection) showNotice(if (statusMsg.code == "trusted") "Dispositivo vinculado" else "Dispositivo conectado")
                } else if (!statusMsg.busy && (statusMsg.code in pairingFailureCodes || statusMsg.code == "closed")) {
                    if (userRequestedConnection && !showCodeSheet) {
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
    LaunchedEffect(backend, liveSnapshot, route.page, route.reference) {
        if (route.page != Page.DEVICE_DETAIL) return@LaunchedEffect
        while (true) {
            connectionDetails = liveSnapshot?.devices.orEmpty()
                .filter { it.connection.status == DeviceConnectionStatus.CONNECTED && it.deviceId.toHex() == route.reference }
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
            val name = alias ?: org.kryptopass.android.pairing.PeerNames.get(idHex) ?: authDev.deviceId.toDefaultName()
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
    fun reconnectDevice(device: PreviewDevice) {
        val id = device.rawDeviceId
        if (id == null) {
            showNotice("No se pudo identificar este dispositivo.")
        } else withNetwork("reconnect", hasOtherRoute = backend?.reconnectRequiresLanPermission(id) == false) {
            pairingAttemptActive = true
            pairingError = null
            if (backend?.reconnectDevice(id) != true) {
                pairingAttemptActive = false
                showNotice(backend?.lastReconnectFailure() ?: "No se pudo iniciar la conexión.")
            }
        }
    }
    val profileIssue = when {
        backend == null -> "La vinculación no está disponible en esta versión."
        // A failed pairing can report trust_error even though the loaded profile is still usable.
        liveSnapshot == null && backendStatus?.code in setOf("profile_error", "trust_error") -> pairingStatusMessage(backendStatus)
        else -> null
    }
    val loadingDevices = backend != null && liveSnapshot == null &&
        (backendStatus == null || backendStatus?.code == "loading_profile") &&
        backendStatus?.profileMissing != true && profileIssue == null
    val selectedDevice = displayDevices.firstOrNull { it.id == route.reference }

    Box(Modifier.fillMaxSize()) {
        when (route.page) {
            Page.DEVICE_DETAIL -> LinkedDeviceDetailScreen(
                device = selectedDevice,
                loading = loadingDevices,
                issue = profileIssue,
                canConnect = backend != null && !isConnecting,
                vaultController = vaultController,
                networkPrivacy = networkPrivacyState,
                onNetworkPrivacyChange = { settings -> updateNetworkPrivacy { settings } },
                onResetAll = { confirmReset = true },
                onRename = {
                    selectedDevice?.let { device ->
                        newAliasInput = getSavedAlias(context, device.id).orEmpty()
                        deviceToRename = device
                    }
                },
                onConnect = { selectedDevice?.let(::reconnectDevice) },
                onDisconnect = { deviceToDisconnect = selectedDevice },
                onForget = { deviceToForget = selectedDevice },
                onCopyFingerprint = {
                    selectedDevice?.let { clipboard.setText(AnnotatedString(it.fingerprint)); showNotice("Huella copiada") }
                },
                onOpenVault = { actions.open(UiRoute(Page.VAULT)) },
                onBack = actions.back,
            )
            Page.DEVICE_DIAGNOSTICS -> if (BuildConfig.DEBUG) DeviceDiagnosticsContent(
                devices = displayDevices,
                availability = syntheticTransferAvailability,
                network = networkPrivacyState,
                available = backend != null,
                busy = isConnecting,
                onRelayOnly = { enabled -> updateNetworkPrivacy { it.copy(relayOnly = enabled) } },
                onSasPreview = { actions.open(UiRoute(Page.SAS_PREVIEW)) },
                onReset = { confirmReset = true },
            )
            else -> LinkedDevicesContent(
                devices = displayDevices,
                loading = loadingDevices,
                available = backend != null,
                issue = profileIssue,
                pairing = isConnecting && pairingAttemptActive,
                onScan = { scanQr() },
                onOpen = { actions.open(UiRoute(Page.DEVICE_DETAIL, reference = it.id)) },
                onCancelPairing = { backend?.cancel() },
                onRefresh = { backend?.refreshProfileState() },
                scrollState = listScroll,
            )
        }
        val showInlineLinkAction = route.page == Page.DEVICES && backend != null && profileIssue == null &&
            !loadingDevices && displayDevices.isEmpty()
        val showLinkAction = route.page == Page.DEVICES && backend != null && !isConnecting && !showInlineLinkAction
        SnackbarHost(hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = if (showLinkAction) 88.dp else 16.dp))
        if (showLinkAction) {
            KryptoFab(
                onClick = { scanQr() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = Icons.Outlined.QrCodeScanner,
                contentDescription = s(R.string.pair_device),
            )
        }
    }

    fun closeHostInvitation() {
        hostInvitation?.cancel()
        hostInvitation = null
        hostInvitationState = null
    }
    // While emojis are compared, the SAS dialog owns the screen; the sheet returns for the result.
    hostInvitationState?.takeIf { it != HostInvitationState.Verifying }?.let { state ->
        HostInvitationSheet(state, onRetry = ::startHostInvitation, onDismiss = ::closeHostInvitation)
    }

    if (showCodeSheet) {
        val message = if (isConnecting && pairingAttemptActive) pairingStatusMessage(backendStatus) else pairingError
        val changeCode: (String) -> Unit = {
            manualInviteCode = it
            isFromQrScan = false
            pairingError = null
        }
        val connect: () -> Unit = { connectWith(manualInviteCode.trim()) }
        val dismiss: () -> Unit = {
            if (isConnecting && pairingAttemptActive) backend?.cancel()
            showCodeSheet = false
            manualInviteCode = ""
            expectedReconnectDevice = null
            isFromQrScan = false
            invitationPreview = null
            pairingAttemptActive = false
            pairingError = null
        }
        ManualDevicePairingSheet(invitationPreview?.host.orEmpty(), invitationPreview?.relayOrigin,
            expectedReconnectDevice != null || invitationPreview?.reconnect == true,
            manualInviteCode, isFromQrScan, isConnecting, message, changeCode, { scanQr() }, connect, dismiss)
    }

    pendingSasChoices?.let { choices ->
        SasVerificationDialog(choices) { decision ->
            sasDecisionCallback?.invoke(decision)
            pendingSasChoices = null
            sasDecisionCallback = null
        }
    }

    if (confirmReset || deviceToForget != null) {
        val forget = deviceToForget
        AlertDialog(
            onDismissRequest = { confirmReset = false; deviceToForget = null },
            title = { Text(if (forget == null) "¿Borrar todas las vinculaciones?" else "¿Olvidar dispositivo?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(if (forget == null)
                "Se cerrarán las conexiones y se eliminarán de este teléfono todos los dispositivos vinculados y sus nombres. Tendrás que vincularlos de nuevo. Tu bóveda y tus claves OpenPGP se conservan."
                else "Se cerrará la conexión y se eliminarán la autorización y el nombre local de «${forget.name}» en este teléfono. También olvida el teléfono en Desktop antes de volver a emparejarlos. La bóveda y OpenPGP se conservan.")
                if (forget != null && canRevoke) PassphraseOption("Perdido o robado: revocar su acceso", null, revokeAccess, true) { revokeAccess = it }
            } },
            confirmButton = { TextButton(onClick = {
                if (forget != null && revokeAccess) { deviceToRevoke = forget; deviceToForget = null; return@TextButton }
                sasDecisionCallback?.invoke(DeviceSasDecision.CANCEL)
                pendingSasChoices = null; sasDecisionCallback = null
                showCodeSheet = false
                manualInviteCode = ""; expectedReconnectDevice = null
                if (forget == null) backend?.resetProfile() else forget.rawDeviceId?.let { backend?.forgetDevice(it) }
                aliasUpdateTick++
                if (route.page == Page.DEVICE_DETAIL) actions.back()
                confirmReset = false; deviceToForget = null
            }) { Text(if (forget == null) "Borrar todas" else "Olvidar", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmReset = false; deviceToForget = null }) { Text("Cancelar") } },
        )
    }

    deviceToRevoke?.let { lost ->
        val id = lost.rawDeviceId
        if (id != null && vaultController != null) KeySignatureDialog(
            vaultController, "Revocar «${lost.name}»", "No se puede deshacer: ese dispositivo tendrá que vincularse como nuevo.",
            "Revocar y olvidar", onDismiss = { deviceToRevoke = null },
        ) { passphrase ->
            val activity = context.fragmentActivity()
            vaultController.revokeDevice(id.copyBytes().toByteString(), passphrase, { authenticateVault(activity, it) }, vaultSync.authority) {
                deviceToRevoke = null
                backend?.forgetDevice(id)
                aliasUpdateTick++
                if (route.page == Page.DEVICE_DETAIL) actions.back()
            }
        }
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
                        "Este nombre solo cambia en tu teléfono.",
                        fontSize = 13.sp,
                        color = extended.textSecondary,
                    )
                    OutlinedTextField(
                        value = newAliasInput,
                        onValueChange = { newAliasInput = it },
                        label = { Text("Nombre del dispositivo") },
                        placeholder = { Text("PC de casa") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                }
            },
            confirmButton = {
                KryptoButton("Guardar", modifier = Modifier, kind = ButtonKind.Primary, onClick = {
                        if (saveAlias(context, dev.id, newAliasInput)) {
                            aliasUpdateTick++
                            deviceToRename = null
                        } else showNotice("No se guardó el nombre. Usa hasta 64 caracteres sin símbolos de control.")
                    })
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
        val recovering = device.connectionStatus in setOf(DeviceConnectionStatus.CONNECTING, DeviceConnectionStatus.RECONNECTING)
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
            title = { Text(if (recovering) "¿Detener conexión?" else "¿Desconectar dispositivo?") },
            text = {
                Text(
                    "Se detendrá la conexión con «${device.name}». Puedes usar Conectar cuando quieras volver a conectarlo.",
                    fontSize = 14.sp,
                    color = extended.textSecondary,
                )
            },
            confirmButton = {
                KryptoButton(if (recovering) "Detener" else "Desconectar", modifier = Modifier, kind = ButtonKind.Danger, onClick = {
                        device.rawDeviceId?.let { id ->
                            if (backend?.disconnectDevice(id) != true) {
                                showNotice("Este dispositivo ya no tiene una conexión pendiente o activa.")
                            } else {
                                showNotice(if (recovering) "Deteniendo reconexión…" else "Desconectando…")
                            }
                        }
                        deviceToDisconnect = null
                    })
            },
            dismissButton = {
                TextButton(onClick = { deviceToDisconnect = null }) {
                    Text("Cancelar", color = extended.textSecondary)
                }
            },
        )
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
private fun ManualDevicePairingSheet(
    host: String, relayOrigin: String?, reconnect: Boolean, code: String, fromQr: Boolean, busy: Boolean,
    message: String?, onCodeChange: (String) -> Unit, onScanQr: () -> Unit,
    onPair: () -> Unit, onDismiss: () -> Unit,
) {
    PairingSheetFrame(s(if (reconnect) R.string.pair_reconnect else R.string.pair_device), onDismiss) {
        InvitationInput(code, fromQr, busy, onCodeChange)
        // A failed code is usually an old QR: scanning again is the way out.
        if (!busy && message != null) KryptoButton(s(R.string.pair_scan), Icons.Outlined.QrCodeScanner, onClick = onScanQr)
        // A pasted code comes from anywhere, so show where it leads. LAN goes first, then the relay.
        if (!fromQr && host.isNotBlank()) PairingDestination(if (relayOrigin.isNullOrBlank()) "Desktop" else "Red local", host)
        if (!fromQr && !relayOrigin.isNullOrBlank()) PairingDestination(
            if (host.isNotBlank()) "Si no hay red local: Internet" else "Señalización por Internet", relayOrigin)
        PairingSubmit(code, busy, message, if (reconnect) "Reconectar" else "Emparejar", onPair)
    }
}

/** What another device scans to pair; screen capture inherits the app's privacy preference. */
@Composable
private fun HostInvitationSheet(state: HostInvitationState, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val colors = LocalKryptoColors.current
    val code = (state as? HostInvitationState.Ready)?.code
    val qr = remember(code) {
        code?.let { text -> runCatching { InvitationQrActivity.encode(text, 720).asImageBitmap() }.getOrNull() }
    }
    PairingSheetFrame("Mi código de vinculación", onDismiss) {
        when (state) {
            HostInvitationState.Preparing -> {
                Text("Preparando el código…", color = colors.textSecondary)
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                KryptoButton("Cancelar", Icons.Outlined.Close, onClick = onDismiss, kind = ButtonKind.Secondary)
            }
            is HostInvitationState.Ready -> {
                var remaining by remember(state.expiresAtMillis) { mutableLongStateOf(0L) }
                LaunchedEffect(state.expiresAtMillis) {
                    while (true) {
                        remaining = ((state.expiresAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                        if (remaining == 0L) break
                        delay(1000)
                    }
                }
                Text(
                    "Escanéalo desde el otro dispositivo. Después los dos comparan los mismos emojis.",
                    color = colors.textSecondary,
                )
                if (state.relayLost) {
                    InlineMessage("Sin relay: este código solo sirve en la misma red local.", kind = MessageKind.Error)
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    if (qr != null) {
                        androidx.compose.foundation.Image(qr, "Código QR de vinculación", Modifier.size(280.dp))
                    } else {
                        Text("No se pudo dibujar el código.", color = colors.textSecondary)
                    }
                }
                Text(
                    "Caduca en %d:%02d".format(remaining / 60, remaining % 60),
                    color = colors.textSecondary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                val context = LocalContext.current
                var copied by remember(state.code) { mutableStateOf(false) }
                KryptoButton(if (copied) "Código copiado" else "Copiar código", Icons.Outlined.ContentCopy, kind = ButtonKind.Secondary) {
                    org.kryptopass.android.security.SensitiveClipboard.copy(context, state.code, remaining.toInt().coerceAtLeast(1))
                    copied = true
                }
                KryptoButton("Cancelar vinculación", Icons.Outlined.Close, onClick = onDismiss, kind = ButtonKind.Secondary)
            }
            HostInvitationState.Connecting, HostInvitationState.Verifying -> {
                Text("Conectando con el otro dispositivo…", color = colors.textSecondary)
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                KryptoButton("Cancelar vinculación", Icons.Outlined.Close, onClick = onDismiss, kind = ButtonKind.Secondary)
            }
            HostInvitationState.Expired -> HostInvitationEnded("El código caducó sin que nadie lo usara.", onRetry, onDismiss)
            is HostInvitationState.Failed -> HostInvitationEnded(hostInvitationFailureText(state.reason), onRetry, onDismiss)
            // Paired and Cancelled close the sheet before it renders.
            HostInvitationState.Paired, HostInvitationState.Cancelled -> Unit
        }
    }
}

@Composable
private fun HostInvitationEnded(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val colors = LocalKryptoColors.current
    Text(message, color = colors.textSecondary)
    KryptoButton("Generar otro código", Icons.Outlined.Refresh, onClick = onRetry, kind = ButtonKind.Secondary)
    KryptoButton("Cerrar", Icons.Outlined.Close, onClick = onDismiss, kind = ButtonKind.Secondary)
}

private fun hostInvitationFailureText(reason: HostInvitationFailure): String = when (reason) {
    HostInvitationFailure.BUSY -> "Hay otra vinculación en curso. Termínala o cancélala e inténtalo de nuevo."
    HostInvitationFailure.NO_NETWORK -> "No hay red local ni conexión a Internet para publicar el código."
    HostInvitationFailure.PROFILE -> "No se pudo cargar la identidad de este teléfono."
    HostInvitationFailure.TRUST -> "No se pudo abrir la lista de dispositivos de confianza."
    HostInvitationFailure.CONNECTION -> "Se perdió la conexión con el otro dispositivo."
    HostInvitationFailure.REJECTED -> "La vinculación se rechazó: los emojis no coincidieron o se canceló en el otro dispositivo."
    HostInvitationFailure.UNAVAILABLE -> "La vinculación no está disponible en esta versión."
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
    onCodeChange: (String) -> Unit) {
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
}

@Composable
private fun PairingSubmit(code: String, busy: Boolean, message: String?, label: String, onPair: () -> Unit) {
    if (!message.isNullOrBlank()) InlineMessage(message, kind = if (busy) MessageKind.Info else MessageKind.Error)
    KryptoButton(label = if (busy) "Conectando…" else label, icon = if (busy) null else Icons.Outlined.Link,
        enabled = code.isNotBlank() && !busy, onClick = onPair,
        kind = ButtonKind.Primary,
    )
}
