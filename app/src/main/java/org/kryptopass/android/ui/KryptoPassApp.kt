package org.kryptopass.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.android.BuildConfig
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.kryptopass.android.vault.LocalVaultController

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun KryptoPassApp(initialRoute: UiRoute = UiRoute(Page.VAULT)) {
    val context = LocalContext.current
    val state = remember {
        PreviewUiState(includeFixtures = false).apply {
            theme = AppearancePreferences.theme(context)
            dynamicColors = AppearancePreferences.dynamicColors(context)
        }
    }
    LaunchedEffect(state.theme, state.dynamicColors) {
        AppearancePreferences.save(context, state.theme, state.dynamicColors)
    }
    val vaultController = remember { LocalVaultController(context.applicationContext) }
    val deviceBackend = remember { DeviceBackendBridgeProvider.get(context.applicationContext) }
    val vaultSync = remember { VaultSyncBridgeProvider.get(context.applicationContext) }
    // Logo downloads obey the same local network policy: with "Exigir VPN" they need a verified VPN.
    LaunchedEffect(deviceBackend) {
        org.kryptopass.android.vault.Favicons.networkAllowed = {
            val privacy = deviceBackend?.networkPrivacyState()
            privacy == null || privacy.settings.mode != DeviceNetworkPrivacyMode.REQUIRE_VPN ||
                (privacy.vpnDetected && privacy.blockReason == DeviceNetworkBlockReason.NONE)
        }
    }
    val vault by vaultController.state.collectAsState()
    val vaultListState = rememberRealVaultListState()
    val toolsScrollState = rememberScrollState()
    val keyListState = rememberLazyListState()
    val deviceListScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val unlockGate = rememberUnlockGate(vaultController)
    val syncState by org.kryptopass.android.sync.SyncActivity.state.collectAsState()
    // Reopen the local ledger after a restart, even when network sync is switched off.
    // Also picks up a ledger created later, when Desktop announces the vault of a pending Sync.
    LaunchedEffect(vaultSync, vault.ready, vault.key?.fingerprint) {
        val fingerprint = vault.key?.fingerprint
        if (vaultSync == null || !vault.ready || fingerprint == null) return@LaunchedEffect
        var unavailable = 0
        while (true) {
            if (!vaultController.state.value.busy) {
                vaultSync.repository { repository ->
                    // Null means this device's identity is unavailable: back off.
                    unavailable = if (repository == null) minOf(unavailable + 1, 4) else 0
                    if (repository != null && !vaultController.state.value.busy && !vaultController.hasVault()) {
                        vaultController.attachVault(repository)
                    }
                }
            }
            delay(if (vaultController.hasVault()) 15_000L else 3_000L shl unavailable)
        }
    }
    // Show revisions that arrive from Desktop while the vault is open.
    LaunchedEffect(vault.unlocked, vault.busy, syncState.lastRoundAtMillis) {
        if (vault.unlocked && !vault.busy) vaultController.reloadIfChanged()
    }
    LaunchedEffect(vault.unlocked) {
        while (vault.unlocked) {
            delay(3_000)
            vaultController.reloadIfChanged()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var syntheticTransfer by remember { mutableStateOf<SyntheticKeyTransferSnapshot?>(null) }
    var pendingOfferDecisionId by remember { mutableStateOf<String?>(null) }
    var realEditorRequest by remember { mutableIntStateOf(0) }
    var folderManagerRequest by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner, vaultController, deviceBackend) {
        deviceBackend?.setSyntheticKeyTransferForeground(
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        )
        deviceBackend?.setHostingForeground(
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                android.util.Log.i("KryptoPassVault", "Vault locked: app left the foreground")
                vaultController.lock()
                deviceBackend?.setSyntheticKeyTransferForeground(false)
                deviceBackend?.setHostingForeground(false)
            }
            if (event == Lifecycle.Event.ON_START) {
                deviceBackend?.setSyntheticKeyTransferForeground(true)
                deviceBackend?.setHostingForeground(true)
                if (!vaultController.state.value.ready) vaultController.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            deviceBackend?.setSyntheticKeyTransferForeground(false)
            deviceBackend?.setHostingForeground(false)
            vaultController.close()
        }
    }
    DisposableEffect(deviceBackend) {
        val subscription = deviceBackend?.observeSyntheticKeyTransfer { syntheticTransfer = it }
        onDispose { subscription?.close() }
    }
    val stack = remember { mutableStateListOf(initialRoute) }
    val route = stack.last()
    // The key store is reread once per received identity, not on every navigation.
    var refreshedTransferId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(syntheticTransfer?.transferId, syntheticTransfer?.phase, route.page, route.reference) {
        val transfer = syntheticTransfer
        if (transfer == null || transfer.phase != SyntheticKeyTransferPhase.OFFERED) {
            pendingOfferDecisionId = null
        }
        if (transfer?.vaultIdentity == true &&
            transfer.phase in setOf(SyntheticKeyTransferPhase.COMPLETE, SyntheticKeyTransferPhase.UNCERTAIN) &&
            refreshedTransferId != transfer.transferId
        ) {
            // The receiver wrote the normal key store; reread it so the vault can unlock.
            refreshedTransferId = transfer.transferId
            vaultController.refresh()
        }
        if (transfer?.phase == SyntheticKeyTransferPhase.IMPORT_READY &&
            (route.page != Page.SYNTHETIC_KEY_IMPORT || route.reference != transfer.transferId)
        ) {
            stack.add(UiRoute(Page.SYNTHETIC_KEY_IMPORT, reference = transfer.transferId, token = state.nextRouteId++))
        }
    }
    LaunchedEffect(vault.unlocked, route.page) {
        if (vault.unlocked && route.page == Page.LOCKED) {
            stack.clear()
            stack.add(UiRoute(Page.VAULT))
        }
    }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var discard by remember { mutableStateOf(false) }
    val previewMessage = s(R.string.preview_action)
    fun leaveRoute() {
        if (route.page == Page.ENTRY_EDITOR) state.drafts.remove(route.draftKey(state.editorDraft(route).kind))
        if (route.page == Page.APPEARANCE) state.appearancePicks.remove(route.token)
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
        else { stack.clear(); stack.add(UiRoute(Page.VAULT)) }
    }
    fun goBack() {
        val dirty = when (route.page) {
            Page.ENTRY_EDITOR -> state.editorDraft(route).dirty
            Page.FOLDER_EDITOR, Page.CONTACT_EDITOR -> state.dirty
            else -> false
        }
        if (dirty) discard = true else leaveRoute()
    }
    val actions = UiActions(
        open = {
            val requested = if (it.page == Page.KEY_OPERATION && it.context == KeyAction.IMPORT.name) {
                it.copy(page = Page.KEY_IMPORT)
            } else it
            if (it.page == Page.FOLDER_EDITOR) {
                val folder = state.folders.find { folder -> folder.id == it.reference }
                state.selectedFolder = folder?.parent ?: it.context.takeIf { id -> state.folders.any { folder -> folder.id == id } }.orEmpty()
                state.selectedColor = folder?.color ?: 0xff3daee9L
                state.dirty = false
            }
            val token = state.nextRouteId++
            val target = if (requested.page == Page.ENTRY_EDITOR) requested.copy(editorKey = "editor-$token", token = token) else requested.copy(token = token)
            stack.add(target)
        },
        back = ::goBack,
        preview = { scope.launch { snackbar.showSnackbar(previewMessage) } },
        notify = { message -> scope.launch { snackbar.showSnackbar(message) } },
        saveEntry = { editor, entry ->
            val index = state.entries.indexOfFirst { it.id == entry.id }
            if (index < 0) state.entries.add(entry) else state.entries[index] = entry
            state.drafts.remove(editor.draftKey(entry.kind))
            val parentKey = editor.linkToEditorKey
            if (parentKey != null && state.drafts.containsKey(parentKey)) {
                state.drafts.getValue(parentKey).relatedEntry = entry.id
                val parentIndex = stack.indexOfLast {
                    it.page == Page.ENTRY_EDITOR && it.draftKey(state.entries.find { entry -> entry.id == it.reference }?.kind
                        ?: EntryKind.entries.firstOrNull { kind -> kind.name.equals(it.context, true) } ?: EntryKind.LOGIN) == parentKey
                }
                while (stack.lastIndex > parentIndex && parentIndex >= 0) stack.removeAt(stack.lastIndex)
            } else if (editor.linkToEntryId != null) {
                val source = state.entries.find { it.id == editor.linkToEntryId }
                if (source != null) state.entries[state.entries.indexOf(source)] = source.copy(presentation = (source.presentation ?: initialPresentation(source.kind, true)).copy(relatedEntry = entry.id))
                while (stack.size > 1 && stack.last().page != Page.ENTRY_DETAIL) stack.removeAt(stack.lastIndex)
            } else {
                stack.removeAt(stack.lastIndex)
                if (stack.lastOrNull()?.page == Page.TYPE_PICKER) stack.removeAt(stack.lastIndex)
                if (stack.lastOrNull()?.let { it.page == Page.ENTRY_DETAIL && it.reference == entry.id } != true) {
                    stack.add(UiRoute(Page.ENTRY_DETAIL, entry.id, token = state.nextRouteId++))
                }
            }
        },
    )
    val roots = listOf(Page.VAULT, Page.KEY_LIST, Page.TOOLS, Page.SETTINGS)
    val isRoot = route.page in roots && route.reference.isEmpty()
    BackHandler(enabled = stack.size > 1 || route.page == Page.ENTRY_EDITOR) {
        goBack()
    }
    KdeTheme(LocalContext.current, state.theme, state.dynamicColors) {
        val extended = LocalKryptoColors.current
        val browsingVault = route.page == Page.VAULT && vault.unlocked
        val titleText = when (route.page) {
            Page.VAULT -> if (route.reference.isNotEmpty()) {
                state.folders.find { it.id == route.reference }?.name ?: s(R.string.folder)
            } else "Bóveda"
            Page.KEY_LIST -> "Claves OpenPGP"
            Page.KEY_DETAIL -> "Identidad OpenPGP"
            Page.KEY_OPERATION -> {
                val act = KeyAction.entries.firstOrNull { it.name == route.context }
                if (act != null) s(act.title) else "Gestionar clave"
            }
            Page.KEY_IMPORT -> "Importar clave desde archivo"
            Page.SYNC_PROGRESS -> "Progreso de Sync"
            Page.SYNTHETIC_KEY_IMPORT -> if (syntheticTransfer?.vaultIdentity == true) "Recibir tu clave" else "Importar clave sintética"
            Page.CONTACTS -> "Contactos OpenPGP"
            Page.CONTACT_EDITOR -> if (route.reference == "new") "Nuevo contacto" else "Editar contacto"
            Page.CONTACT_LINK -> "Vincular contacto"
            Page.TOOLS -> "Herramientas"
            Page.PASSWORD_GENERATOR -> "Generador de contraseñas"
            Page.IMPORT -> "Importar bóveda"
            Page.IMPORT_REVIEW -> "Revisar importación"
            Page.BACKUP -> "Copia de seguridad"
            Page.RESTORE -> "Restaurar copia"
            Page.RESTORE_REVIEW -> "Revisar restauración"
            Page.BROWSER -> "Extensión de navegador"
            Page.BROWSER_PAIRING -> "Vincular navegador"
            Page.BROWSER_ACCESS -> "Solicitud de autorrelleno"
            Page.SETTINGS -> "Ajustes"
            Page.ABOUT -> "Acerca de KryptoPass"
            Page.SHORTCUTS -> "Atajos de teclado"
            Page.ONLINE -> "Servicios online"
            Page.LOCKED -> "Bóveda bloqueada"
            Page.ERROR -> "Error"
            Page.EMPTY -> "Bóveda vacía"
            Page.ENTRY_DETAIL -> "Detalle del elemento"
            Page.ENTRY_EDITOR -> if (route.reference == "new") "Nuevo elemento" else "Editar elemento"
            Page.VERSION_DETAIL -> "Detalle de versión"
            Page.FOLDERS -> "Gestionar carpetas"
            Page.FOLDER_EDITOR -> if (route.reference.isEmpty() || route.reference == "new") "Nueva carpeta" else "Editar carpeta"
            Page.MOVE_ENTRY -> if (route.context == "related") "Elemento relacionado" else "Elegir carpeta"
            Page.MOVE_FOLDER -> "Mover carpeta"
            Page.RECIPIENTS -> "Quién tiene acceso"
            Page.APPEARANCE -> "Icono y color"
            Page.HISTORY -> "Historial"
            Page.ACTIVITY -> "Actividad"
            Page.QR -> "Código QR"
            Page.FILE_PICKER -> "Elegir archivo"
            Page.TYPE_PICKER -> "Nuevo elemento"
            Page.DEVICES -> "Dispositivos vinculados"
            Page.DEVICE_DETAIL -> s(R.string.device_details)
            Page.DEVICE_DIAGNOSTICS -> s(R.string.device_diagnostics)
            Page.SAS_PREVIEW -> s(R.string.sas_preview)
        }

        CompositionLocalProvider(LocalUnlockGate provides unlockGate) {
        Scaffold(
            modifier = Modifier.testTag("screen-${route.page.name}"),
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    modifier = Modifier.testTag("app-top-bar"),
                    title = {
                        Text(
                            text = titleText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Bold,
                            fontSize = if (browsingVault) 28.sp else 22.sp,
                            modifier = Modifier
                                .padding(start = if (isRoot) 8.dp else 0.dp)
                                .semantics { heading() },
                        )
                    },
                    windowInsets = WindowInsets.statusBars,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (browsingVault) MaterialTheme.colorScheme.background else extended.topBarBackground,
                        titleContentColor = extended.textPrimary,
                        navigationIconContentColor = extended.textPrimary,
                        actionIconContentColor = extended.textPrimary,
                    ),
                    navigationIcon = {
                        if (!isRoot) {
                            IconButton(onClick = ::goBack, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = s(R.string.go_back))
                            }
                        }
                    },
                    actions = {
                        if (isRoot) {
                            IconButton(onClick = { actions.open(UiRoute(Page.SYNC_PROGRESS)) }, modifier = Modifier.size(48.dp)) {
                                SyncStatusIcon(syncState, vault.busy)
                            }
                        }
                        if (isRoot) {
                            IconButton(
                                onClick = {
                                    vaultController.lock()
                                    stack.clear()
                                    stack.add(UiRoute(Page.VAULT))
                                    actions.notify("Bóveda bloqueada")
                                },
                                enabled = vault.unlocked && !vault.busy,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Outlined.Lock, contentDescription = "Bloquear bóveda")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (isRoot && route.page != Page.LOCKED && !WindowInsets.isImeVisible) {
                    NavigationBar(
                        containerColor = extended.bottomNavBackground,
                        windowInsets = NavigationBarDefaults.windowInsets,
                    ) {
                            val navItems = listOf(
                                Triple(Page.VAULT, "Bóveda", Icons.Outlined.Shield),
                                Triple(Page.KEY_LIST, "Claves", Icons.Outlined.Key),
                                Triple(Page.TOOLS, "Herramientas", Icons.Outlined.Build),
                                Triple(Page.SETTINGS, "Ajustes", Icons.Outlined.Settings),
                            )
                            navItems.forEach { (page, label, icon) ->
                                val selected = route.page == page
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        if (!selected) {
                                            stack.clear()
                                            stack.add(UiRoute(page))
                                        }
                                    },
                                    icon = { Icon(icon, contentDescription = null) },
                                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = extended.chipSelectedText,
                                        selectedTextColor = extended.textPrimary,
                                        indicatorColor = extended.chipSelectedBackground,
                                        unselectedIconColor = extended.textSecondary,
                                        unselectedTextColor = extended.textSecondary,
                                    ),
                                )
                            }
                    }
                }
            },
            floatingActionButton = {
                if (route.page == Page.VAULT && vault.unlocked && !vault.busy && !WindowInsets.isImeVisible) {
                    var menuOpen by remember { mutableStateOf(false) }
                    val rotation by animateFloatAsState(if (menuOpen) 45f else 0f, label = "create-menu-rotation")
                    Box(Modifier.padding(end = 4.dp)) {
                        FloatingActionButton(
                            onClick = { menuOpen = !menuOpen },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = if (menuOpen) "Cerrar menú de acciones" else "Abrir menú de acciones", modifier = Modifier.rotate(rotation))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Nuevo elemento") },
                                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                                onClick = { menuOpen = false; realEditorRequest++ },
                            )
                            DropdownMenuItem(
                                text = { Text("Carpetas") },
                                leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                                onClick = { menuOpen = false; folderManagerRequest++ },
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) {
                key(route) {
                    if (route.page.pendingOnAndroid) PendingFeatureScreen(route.page, actions)
                    else when (route.page) {
                        Page.VAULT, Page.LOCKED -> LocalVaultScreen(vaultController, editorRequest = realEditorRequest, folderRequest = folderManagerRequest,
                            openDetail = { actions.open(UiRoute(Page.ENTRY_DETAIL, it)) },
                            openKeys = { actions.open(UiRoute(Page.KEY_LIST)) },
                            openManualImport = { actions.open(UiRoute(Page.KEY_IMPORT)) },
                            openDevices = { actions.open(UiRoute(Page.DEVICES)) },
                            notify = actions.notify,
                            vaultListState = vaultListState)
                        Page.TYPE_PICKER, Page.ENTRY_DETAIL, Page.VERSION_DETAIL, Page.ENTRY_EDITOR -> LocalVaultScreen(vaultController,
                            detailEntryId = route.reference.takeIf { route.page == Page.ENTRY_DETAIL },
                            closeDetail = actions.back,
                            openKeys = { actions.open(UiRoute(Page.KEY_LIST)) },
                            openManualImport = { actions.open(UiRoute(Page.KEY_IMPORT)) },
                            openDevices = { actions.open(UiRoute(Page.DEVICES)) },
                            notify = actions.notify,
                            vaultListState = vaultListState)
                        Page.FOLDERS, Page.FOLDER_EDITOR, Page.MOVE_ENTRY, Page.MOVE_FOLDER, Page.APPEARANCE, Page.RECIPIENTS -> OrganizationScreen(route, state, actions)
                        Page.HISTORY, Page.ACTIVITY, Page.QR -> EntryExtrasScreen(route, actions)
                        Page.KEY_LIST, Page.KEY_DETAIL, Page.KEY_OPERATION -> {
                            val realKey = vault.key
                            if (realKey == null) LocalVaultScreen(vaultController, keyOnly = true, notify = actions.notify,
                                openManualImport = { actions.open(UiRoute(Page.KEY_IMPORT)) },
                                openDevices = { actions.open(UiRoute(Page.DEVICES)) },
                                vaultListState = vaultListState)
                            else {
                                when (route.page) {
                                    Page.KEY_LIST -> HeldKeysScreen(
                                        vaultController, actions.notify,
                                        openAdvanced = { actions.open(UiRoute(Page.KEY_DETAIL, it)) },
                                        openImport = { actions.open(UiRoute(Page.KEY_IMPORT)) },
                                        listState = keyListState,
                                    )
                                    Page.KEY_DETAIL -> RealKeyDetailScreen(vaultController, actions.notify)
                                    else -> KeyOperationScreen(route, actions)
                                }
                            }
                        }
                        Page.KEY_IMPORT -> LocalVaultScreen(vaultController, keyOnly = true, manualImport = true,
                            vaultListState = vaultListState)
                        Page.SYNC_PROGRESS -> SyncProgressScreen()
                        Page.SYNTHETIC_KEY_IMPORT -> SyntheticKeyImportScreen(
                            transferId = route.reference,
                            snapshot = syntheticTransfer,
                            backend = deviceBackend,
                            onDone = ::leaveRoute,
                        )
                        Page.CONTACTS, Page.CONTACT_EDITOR, Page.CONTACT_LINK -> ContactsScreen(route, state, actions)
                        Page.TOOLS -> ToolsScreen(actions, scrollState = toolsScrollState)
                        Page.BACKUP -> BackupExportScreen(vaultController)
                        Page.RESTORE -> BackupRestoreScreen(vaultController, actions)
                        Page.IMPORT, Page.IMPORT_REVIEW, Page.RESTORE_REVIEW -> TransferScreen(route, state, actions)
                        Page.BROWSER, Page.BROWSER_PAIRING, Page.BROWSER_ACCESS -> BrowserScreen(route, state, actions)
                        Page.FILE_PICKER -> FilePickerScreen(route, state, actions)
                        Page.PASSWORD_GENERATOR -> PasswordGeneratorScreen(route, state, actions)
                        Page.ONLINE, Page.SETTINGS, Page.SHORTCUTS, Page.ABOUT, Page.ERROR, Page.EMPTY -> PreferencesScreen(route, state, actions,
                            settingsScroll = settingsScroll)
                        Page.DEVICES, Page.DEVICE_DETAIL -> DevicesScreen(route, actions, vaultController,
                            listScroll = deviceListScroll)
                        Page.DEVICE_DIAGNOSTICS -> if (BuildConfig.DEBUG) {
                            DevicesScreen(route, actions, vaultController, listScroll = deviceListScroll)
                        } else {
                            PreferencesScreen(UiRoute(Page.SETTINGS), state, actions, settingsScroll = settingsScroll)
                        }
                        Page.SAS_PREVIEW -> if (BuildConfig.DEBUG) {
                            SasPreviewScreen()
                        } else {
                            PreferencesScreen(UiRoute(Page.SETTINGS), state, actions, settingsScroll = settingsScroll)
                        }
                    }
                }
            }
        }
        UnlockGateHost(unlockGate, vaultController)
        }
        val offeredTransfer = syntheticTransfer?.takeIf {
            it.phase == SyntheticKeyTransferPhase.OFFERED && pendingOfferDecisionId != it.transferId
        }
        if (offeredTransfer != null) {
            AlertDialog(
                onDismissRequest = {
                    if (deviceBackend?.decideSyntheticKeyTransfer(offeredTransfer.transferId, false) == true) {
                        pendingOfferDecisionId = offeredTransfer.transferId
                    }
                },
                title = { Text(if (offeredTransfer.vaultIdentity) "Desktop quiere enviarte tu clave" else "Solicitud de clave de prueba") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (offeredTransfer.vaultIdentity) {
                            Text("${offeredTransfer.senderLabel} ofrece una clave privada OpenPGP. Acepta solo si elegiste esta clave e iniciaste el envío en Desktop.")
                            Text("Fingerprint: ${offeredTransfer.fingerprint}")
                            Text("Debe ser exactamente el mismo que muestra Desktop.", fontWeight = FontWeight.SemiBold)
                        } else {
                            Text("${offeredTransfer.senderLabel} ofrece una clave OpenPGP sintética para guardarla en el almacén aislado de pruebas.")
                            Text("Fingerprint: ${offeredTransfer.fingerprint}")
                            Text("Tamaño: ${offeredTransfer.totalSize} bytes")
                            Text("Es material de prueba. Nunca lo uses con secretos reales.", fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (deviceBackend?.decideSyntheticKeyTransfer(offeredTransfer.transferId, true) == true) {
                            pendingOfferDecisionId = offeredTransfer.transferId
                            if (stack.lastOrNull()?.let {
                                    it.page == Page.SYNTHETIC_KEY_IMPORT && it.reference == offeredTransfer.transferId
                                } != true
                            ) {
                                stack.add(UiRoute(
                                    Page.SYNTHETIC_KEY_IMPORT,
                                    reference = offeredTransfer.transferId,
                                    token = state.nextRouteId++,
                                ))
                            }
                            scope.launch {
                                snackbar.showSnackbar(
                                    if (offeredTransfer.vaultIdentity) "Oferta aceptada; esperando tu clave."
                                    else "Oferta aceptada; esperando la clave sintética.",
                                )
                            }
                        }
                    }) { Text("Aceptar oferta") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (deviceBackend?.decideSyntheticKeyTransfer(offeredTransfer.transferId, false) == true) {
                            pendingOfferDecisionId = offeredTransfer.transferId
                        }
                    }) { Text("Rechazar") }
                },
            )
        }
        if (discard) ConfirmDialog(s(R.string.discard_title), s(R.string.discard_message), s(R.string.discard),
            onDismiss = { discard = false }, onConfirm = {
                discard = false; state.dirty = false
                state.folderDrafts.remove(route.reference)
                leaveRoute()
            })
    }
}
