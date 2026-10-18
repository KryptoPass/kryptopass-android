package org.kryptopass.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.kryptopass.android.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KryptoPassApp(initialRoute: UiRoute = UiRoute(Page.VAULT)) {
    val state = remember { PreviewUiState() }
    val stack = remember { mutableStateListOf(initialRoute) }
    val route = stack.last()
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snackbar = remember { SnackbarHostState() }
    var discard by remember { mutableStateOf(false) }
    var showTypeChooser by remember { mutableStateOf(false) }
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
            if (it.page == Page.FOLDER_EDITOR) {
                val folder = state.folders.find { folder -> folder.id == it.reference }
                state.selectedFolder = folder?.parent ?: it.context.takeIf { id -> state.folders.any { folder -> folder.id == id } }.orEmpty()
                state.selectedColor = folder?.color ?: 0xff3daee9L
                state.dirty = false
            }
            val token = state.nextRouteId++
            val target = if (it.page == Page.ENTRY_EDITOR) it.copy(editorKey = "editor-$token", token = token) else it.copy(token = token)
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
        val titleText = when (route.page) {
            Page.VAULT -> if (route.reference.isNotEmpty()) {
                state.folders.find { it.id == route.reference }?.name ?: s(R.string.folder)
            } else "Bóveda"
            Page.KEY_LIST -> "Claves OpenPGP"
            Page.KEY_DETAIL -> previewKeys.find { it.id == route.reference }?.name ?: "Detalle de clave"
            Page.KEY_OPERATION -> {
                val act = KeyAction.entries.firstOrNull { it.name == route.context }
                if (act != null) s(act.title) else "Gestionar clave"
            }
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
        }

        Scaffold(
            modifier = Modifier.testTag("screen-${route.page.name}"),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    modifier = Modifier.testTag("app-top-bar"),
                    title = {
                        Text(
                            text = titleText,
                            maxLines = 1,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            modifier = Modifier
                                .padding(start = if (isRoot) 8.dp else 0.dp)
                                .semantics { heading() },
                        )
                    },
                    windowInsets = WindowInsets.statusBars,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = extended.topBarBackground,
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
                        if (route.page == Page.KEY_LIST) {
                            HintIconButton(
                                label = s(R.string.create_key),
                                icon = Icons.Outlined.Add,
                            ) {
                                actions.open(UiRoute(Page.KEY_OPERATION, context = KeyAction.CREATE.name))
                            }
                        }
                        if (isRoot) {
                            IconButton(onClick = { actions.open(UiRoute(Page.LOCKED)) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Lock, contentDescription = s(R.string.lock_preview))
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (isRoot && route.page != Page.LOCKED) {
                    Surface(
                        color = extended.bottomNavBackground,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .height(64.dp)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceAround,
                        ) {
                            val navItems = listOf(
                                Triple(Page.VAULT, "Bóveda", Icons.Outlined.Shield),
                                Triple(Page.KEY_LIST, "Claves", Icons.Outlined.Key),
                                Triple(Page.TOOLS, "Herramientas", Icons.Outlined.Build),
                                Triple(Page.SETTINGS, "Ajustes", Icons.Outlined.Settings),
                            )
                            navItems.forEach { (page, label, icon) ->
                                val selected = route.page == page
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clickable {
                                            if (route.page != page) {
                                                stack.clear()
                                                stack.add(UiRoute(page))
                                            }
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (selected) extended.chipSelectedBackground else Color.Transparent,
                                        modifier = Modifier.size(width = 56.dp, height = 28.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                icon,
                                                contentDescription = label,
                                                tint = if (selected) extended.chipSelectedText else extended.textSecondary,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) extended.chipSelectedText else extended.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            floatingActionButton = {
                if (route.page == Page.VAULT) {
                    KryptoFab(onClick = { showTypeChooser = true })
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                key(route) {
                    when (route.page) {
                        Page.VAULT -> VaultScreen(state, actions, route)
                        Page.TYPE_PICKER -> TypePickerScreen(route, actions)
                        Page.ENTRY_DETAIL, Page.VERSION_DETAIL -> EntryDetailScreen(route, state, actions)
                        Page.ENTRY_EDITOR -> EntryEditorScreen(route, state, actions)
                        Page.FOLDERS, Page.FOLDER_EDITOR, Page.MOVE_ENTRY, Page.MOVE_FOLDER, Page.APPEARANCE, Page.RECIPIENTS -> OrganizationScreen(route, state, actions)
                        Page.HISTORY, Page.ACTIVITY, Page.QR -> EntryExtrasScreen(route, actions)
                        Page.KEY_LIST -> KeyListScreen(actions)
                        Page.KEY_DETAIL -> KeyDetailScreen(route, actions)
                        Page.KEY_OPERATION -> KeyOperationScreen(route, actions)
                        Page.CONTACTS, Page.CONTACT_EDITOR, Page.CONTACT_LINK -> ContactsScreen(route, state, actions)
                        Page.TOOLS -> ToolsScreen(actions)
                        Page.IMPORT, Page.IMPORT_REVIEW, Page.BACKUP, Page.RESTORE, Page.RESTORE_REVIEW -> TransferScreen(route, state, actions)
                        Page.BROWSER, Page.BROWSER_PAIRING, Page.BROWSER_ACCESS -> BrowserScreen(route, state, actions)
                        Page.FILE_PICKER -> FilePickerScreen(route, state, actions)
                        Page.PASSWORD_GENERATOR -> PasswordGeneratorScreen(route, state, actions)
                        Page.ONLINE, Page.SETTINGS, Page.SHORTCUTS, Page.ABOUT, Page.LOCKED, Page.ERROR, Page.EMPTY -> PreferencesScreen(route, state, actions)
                        Page.DEVICES -> DevicesScreen(route, state, actions)
                    }
                }
            }
        }
        if (showTypeChooser) {
            TypeChooserBottomSheet(
                onDismissRequest = { showTypeChooser = false },
                onSelectKind = { kind ->
                    showTypeChooser = false
                    actions.open(UiRoute(Page.ENTRY_EDITOR, "new", kind.name))
                }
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
