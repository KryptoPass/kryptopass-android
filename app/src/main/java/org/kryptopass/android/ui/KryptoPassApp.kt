package org.kryptopass.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    val root = route.page in roots
    BackHandler(enabled = stack.size > 1 || drawer.isOpen || route.page == Page.ENTRY_EDITOR) {
        if (drawer.isOpen) scope.launch { drawer.close() } else goBack()
    }
    KdeTheme(LocalContext.current, state.theme, state.dynamicColors) {
        val extended = LocalKryptoColors.current
        ModalNavigationDrawer(modifier = Modifier.fillMaxSize().testTag("app-viewport"), drawerState = drawer, gesturesEnabled = root, drawerContent = {
            ModalDrawerSheet(modifier = Modifier.fillMaxHeight().testTag("navigation-drawer-sheet")) {
                Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(24.dp))
                Text(s(R.string.app_name), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 24.dp))
                Text(s(R.string.preview_notice), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(24.dp))
                listOf("all" to R.string.all_entries, "favorites" to R.string.favorites, "trash" to R.string.trash).forEach { (id, label) ->
                    NavigationDrawerItem(label = { Text(s(label)) }, selected = state.scope == id,
                        icon = { Icon(when (id) { "favorites" -> Icons.Outlined.FavoriteBorder; "trash" -> Icons.Outlined.DeleteOutline; else -> Icons.Outlined.Inventory2 }, null) },
                        onClick = { state.scope = id; stack.clear(); stack.add(UiRoute(Page.VAULT)); scope.launch { drawer.close() } },
                        modifier = Modifier.padding(horizontal = 12.dp))
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                state.folders.forEach { folder ->
                    NavigationDrawerItem(label = { Text(folder.name) }, selected = state.scope == folder.id,
                        icon = { Icon(Icons.Outlined.Folder, null) },
                        onClick = { state.scope = folder.id; stack.clear(); stack.add(UiRoute(Page.VAULT)); scope.launch { drawer.close() } },
                        modifier = Modifier.padding(start = if (folder.parent.isEmpty()) 12.dp else 28.dp, end = 12.dp))
                }
                NavigationDrawerItem(label = { Text(s(R.string.manage_folders)) }, selected = false,
                    icon = { Icon(Icons.Outlined.FolderOpen, null) }, onClick = { scope.launch { drawer.close() }; actions.open(UiRoute(Page.FOLDERS)) },
                    modifier = Modifier.padding(horizontal = 12.dp))
                Spacer(Modifier.height(16.dp))
                }
            }
        }) {
            Scaffold(
                modifier = Modifier.testTag("screen-${route.page.name}"),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                containerColor = extended.cardBackground,
                topBar = {
                    TopAppBar(
                        modifier = Modifier.testTag("app-top-bar"),
                        title = {
                            Text(
                                text = s(route.page.title),
                                maxLines = 1,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                modifier = Modifier.semantics { heading() }
                            )
                        },
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = extended.topBarBackground,
                            titleContentColor = extended.textPrimary,
                            navigationIconContentColor = extended.textPrimary,
                            actionIconContentColor = extended.textPrimary,
                        ),
                        navigationIcon = {
                            HintIconButton(
                                s(if (root) R.string.open_navigation else R.string.go_back),
                                if (root) Icons.Outlined.Menu else Icons.AutoMirrored.Outlined.ArrowBack,
                            ) { if (root) scope.launch { drawer.open() } else goBack() }
                        },
                        actions = {
                            if (route.page == Page.VAULT) {
                                HintIconButton(s(R.string.new_entry), Icons.Outlined.Add, Modifier.testTag("create-entry-action")) {
                                    showTypeChooser = true
                                }
                            }
                            if (root) {
                                HintIconButton(s(R.string.lock_preview), Icons.Outlined.Lock) {
                                    actions.open(UiRoute(Page.LOCKED))
                                }
                            }
                        }
                    )
                },
                bottomBar = {
                    if (root) {
                        NavigationBar(
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            containerColor = extended.bottomNavBackground,
                        ) {
                            roots.forEach { page ->
                                NavigationBarItem(
                                    selected = route.page == page,
                                    onClick = { stack.clear(); stack.add(UiRoute(page)) },
                                    label = { Text(s(page.title)) },
                                    icon = {
                                        Icon(when (page) {
                                            Page.VAULT -> Icons.Outlined.Shield; Page.KEY_LIST -> Icons.Outlined.Key
                                            Page.TOOLS -> Icons.Outlined.GridView; else -> Icons.Outlined.Settings
                                        }, null)
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = extended.chipSelectedBackground,
                                        selectedIconColor = extended.chipSelectedText,
                                        selectedTextColor = extended.textPrimary,
                                        unselectedIconColor = extended.textSecondary,
                                        unselectedTextColor = extended.textSecondary,
                                    )
                                )
                            }
                        }
                    }
                },
                floatingActionButton = {
                    if (route.page == Page.VAULT) {
                        KryptoFab(onClick = { showTypeChooser = true })
                    } else if (route.page == Page.KEY_LIST) {
                        ExtendedFloatingActionButton(
                            onClick = { actions.open(UiRoute(Page.KEY_OPERATION, context = KeyAction.CREATE.name)) },
                            icon = { Icon(Icons.Outlined.Add, null) },
                            text = { Text(s(R.string.create_key)) },
                            containerColor = Color(0xFF3B7BFF),
                            contentColor = Color.White,
                        )
                    }
                },
                snackbarHost = { SnackbarHost(snackbar) },
            ) { padding ->
                Box(Modifier.padding(padding)) {
                    key(route) {
                    when (route.page) {
                        Page.VAULT -> VaultScreen(state, actions)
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
                    }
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
