@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.core.os.ConfigurationCompat
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import org.kryptopass.android.R
import org.kryptopass.android.security.ClipboardCleanupPreferences
import org.kryptopass.android.security.SensitiveClipboard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.android.vault.EntryContent
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.TotpConfig
import org.kryptopass.android.vault.TotpGenerator
import org.kryptopass.android.vault.displayRows

/** Badge kind for a real entry; content Android cannot read shows as a custom item. */
private val LocalVaultEntry.badgeKind: EntryKind
    get() = kind.toEntryKind()

internal fun LocalEntryKind.toEntryKind(): EntryKind = when (this) {
    LocalEntryKind.LOGIN -> EntryKind.LOGIN
    LocalEntryKind.NOTE -> EntryKind.NOTE
    LocalEntryKind.CARD -> EntryKind.CARD
    LocalEntryKind.TOTP -> EntryKind.TOTP
    LocalEntryKind.IDENTITY -> EntryKind.IDENTITY
    LocalEntryKind.WIFI -> EntryKind.WIFI
    LocalEntryKind.SSH_KEY -> EntryKind.SSH
    LocalEntryKind.LICENSE -> EntryKind.LICENSE
    LocalEntryKind.CUSTOM, LocalEntryKind.UNSUPPORTED -> EntryKind.CUSTOM
}

private val LocalVaultEntry.subtitle: String
    get() = when {
        hasConflict -> "Conflicto: ambas versiones conservadas"
        !contentSupported -> "Solo lectura en Android"
        kind == LocalEntryKind.LOGIN -> username
        kind == LocalEntryKind.NOTE -> "Nota"
        kind == LocalEntryKind.CARD -> "Tarjeta"
        kind == LocalEntryKind.TOTP -> "Código TOTP"
        kind == LocalEntryKind.IDENTITY -> "Identidad"
        kind == LocalEntryKind.WIFI -> "Red Wi-Fi"
        kind == LocalEntryKind.LICENSE -> "Licencia"
        kind == LocalEntryKind.SSH_KEY -> "Clave SSH"
        else -> "Personalizado"
    }

/** Vault-list state that outlives a trip to the detail screen, including the scroll position. */
@Stable
class RealVaultListState(val scroll: LazyListState = LazyListState()) {
    val search = mutableStateOf("")
    val sortByName = mutableStateOf(false)
    val mode = mutableStateOf("all")
    val kind = mutableStateOf<EntryKind?>(null)
    val folderFilter = mutableStateOf<List<String>?>(null)
}

private val RealVaultListStateSaver = mapSaver(
    save = { state ->
        mapOf(
            "index" to state.scroll.firstVisibleItemIndex,
            "offset" to state.scroll.firstVisibleItemScrollOffset,
            "search" to state.search.value,
            "sort" to state.sortByName.value,
            "mode" to state.mode.value,
            "kind" to state.kind.value?.name,
            "folder" to state.folderFilter.value?.let { ArrayList(it) },
        )
    },
    restore = { values ->
        RealVaultListState(
            LazyListState(
                firstVisibleItemIndex = values["index"] as? Int ?: 0,
                firstVisibleItemScrollOffset = values["offset"] as? Int ?: 0,
            ),
        ).apply {
            search.value = values["search"] as? String ?: ""
            sortByName.value = values["sort"] as? Boolean ?: false
            mode.value = values["mode"] as? String ?: "all"
            kind.value = (values["kind"] as? String)?.let { name ->
                runCatching { EntryKind.valueOf(name) }.getOrNull()
            }
            folderFilter.value = (values["folder"] as? List<*>)?.filterIsInstance<String>()
        }
    },
)

@Composable
fun rememberRealVaultListState(): RealVaultListState =
    rememberSaveable(saver = RealVaultListStateSaver) { RealVaultListState() }

/** Compact vault browser; folder tags filter only entries stored at that exact path. */
@Composable
fun RealVaultList(
    entries: List<LocalVaultEntry>,
    unsupportedCount: Int,
    busy: Boolean,
    error: String?,
    onOpen: (LocalVaultEntry) -> Unit,
    onLock: () -> Unit = {},
    iconImages: Map<String, android.graphics.Bitmap> = emptyMap(),
    listState: RealVaultListState = rememberRealVaultListState(),
    onCreate: (() -> Unit)? = null,
) {
    val extended = LocalKryptoColors.current
    val focusManager = LocalFocusManager.current
    val keyboardVisible = WindowInsets.isImeVisible
    val scope = rememberCoroutineScope()
    var search by listState.search
    var sortByName by listState.sortByName
    var mode by listState.mode
    var kind by listState.kind
    var folderFilter by listState.folderFilter
    var filtersOpen by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    fun resetScroll() { scope.launch { listState.scroll.scrollToItem(0) } }
    fun clearFilters() {
        search = ""
        kind = null
        folderFilter = null
        resetScroll()
    }

    // Tombstones remain in the ledger; only live records belong in the list.
    val live = remember(entries) { entries.filter { !it.isTombstone } }
    val term = search.trim()
    val scoped = remember(live, mode) {
        live.filter { entry ->
            when (mode) {
                "trash" -> entry.trashed
                "favorites" -> entry.favorite && !entry.trashed
                else -> !entry.trashed
            }
        }
    }
    val folders = remember(live) {
        live.flatMap { entry -> entry.folder.indices.map { entry.folder.take(it + 1) } }
            .distinct().sortedBy { it.joinToString(" / ").lowercase() }
    }
    val folderCounts = remember(scoped) { scoped.groupingBy { it.folder }.eachCount() }
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: java.util.Locale.ROOT
    val collator = remember(locale) { java.text.Collator.getInstance(locale) }
    val shown = remember(scoped, term, kind, sortByName, folderFilter, collator) {
        val matching = scoped.filter { entry ->
            val kindMatch = kind == null || entry.badgeKind == kind
            val termMatch = term.isEmpty() ||
                entry.title.contains(term, ignoreCase = true) ||
                entry.folder.any { it.contains(term, ignoreCase = true) } ||
                (entry.kind == LocalEntryKind.LOGIN && (entry.username.contains(term, ignoreCase = true) ||
                    entry.urls.any { it.contains(term, ignoreCase = true) }))
            val folderMatch = folderFilter?.let { entry.folder == it } ?: true
            kindMatch && termMatch && folderMatch
        }
        if (sortByName) matching.sortedWith { left, right -> collator.compare(left.title, right.title) } else matching
    }
    val trashCount = remember(live) { live.count { it.trashed } }
    val activeFilterCount = (if (kind != null) 1 else 0) + (if (folderFilter != null) 1 else 0)
    val hasFilters = term.isNotEmpty() || activeFilterCount > 0

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            VaultSearchBar(
                value = search,
                activeFilterCount = activeFilterCount,
                onValueChange = { search = it; resetScroll() },
                onOpenFilters = { focusManager.clearFocus(); filtersOpen = true },
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = listState.scroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!keyboardVisible) {
                    item(key = "vault-scopes") {
                        VaultScopeSelector(
                            selectedMode = mode,
                            trashCount = trashCount,
                            onSelect = { mode = it; resetScroll() },
                        )
                    }
                    if (folders.isNotEmpty()) item(key = "vault-folder-tags") {
                        VaultFolderTags(
                            folders = folders,
                            folderCounts = folderCounts,
                            selectedFolder = folderFilter,
                            onSelect = { folderFilter = it; resetScroll() },
                        )
                    }
                    if (activeFilterCount > 0) item(key = "vault-active-filters") {
                        VaultActiveFilterTags(
                            kind = kind,
                            folder = folderFilter,
                            onClearKind = { kind = null; resetScroll() },
                            onClearFolder = { folderFilter = null; resetScroll() },
                        )
                    }
                }
                item(key = "vault-summary") {
                    Row(
                        Modifier.fillMaxWidth().height(40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            quantityStringResource(R.plurals.entry_count, shown.size, shown.size),
                            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelLarge,
                            color = extended.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Box {
                            TextButton(
                                onClick = { sortMenuOpen = true },
                                modifier = Modifier.height(36.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Sort, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    s(if (sortByName) R.string.vault_sort_by_name else R.string.vault_sort_original),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(16.dp))
                            }
                            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                listOf(false to R.string.vault_sort_original, true to R.string.vault_sort_by_name).forEach { (byName, label) ->
                                    DropdownMenuItem(
                                        text = { Text(s(label)) },
                                        leadingIcon = {
                                            if (sortByName == byName) Icon(Icons.Outlined.Check, null)
                                            else Spacer(Modifier.size(24.dp))
                                        },
                                        onClick = { sortByName = byName; sortMenuOpen = false; resetScroll() },
                                    )
                                }
                            }
                        }
                    }
                }
                if (unsupportedCount > 0) item {
                    InfoCard(quantityStringResource(R.plurals.vault_unsupported_count, unsupportedCount, unsupportedCount))
                }
                if (error != null && shown.isNotEmpty()) item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Outlined.ErrorOutline, null)
                            Text(error, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (shown.isEmpty()) item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(40.dp))
                        else Icon(
                            when {
                                error != null -> Icons.Outlined.ErrorOutline
                                hasFilters -> Icons.Outlined.SearchOff
                                mode == "trash" -> Icons.Outlined.DeleteOutline
                                mode == "favorites" -> Icons.Outlined.StarOutline
                                else -> Icons.Outlined.Inventory2
                            },
                            null, Modifier.size(48.dp), tint = extended.textSecondary,
                        )
                        Text(
                            s(when {
                                busy -> R.string.vault_loading
                                error != null -> R.string.error_title
                                hasFilters -> R.string.vault_no_results
                                mode == "trash" -> R.string.vault_trash_empty
                                mode == "favorites" -> R.string.vault_favorites_empty
                                else -> R.string.vault_empty_title
                            }),
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center, color = extended.textPrimary,
                        )
                        Text(
                            error ?: s(when {
                                busy -> R.string.vault_loading_hint
                                hasFilters -> R.string.vault_no_results_hint
                                mode == "trash" -> R.string.vault_trash_empty_hint
                                mode == "favorites" -> R.string.vault_favorites_empty_hint
                                else -> R.string.vault_empty_hint
                            }),
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.textSecondary, textAlign = TextAlign.Center,
                        )
                        if (!busy && error == null) {
                            when {
                                hasFilters -> FilledTonalButton(onClick = ::clearFilters) { Text(s(R.string.vault_clear_search_filters)) }
                                mode != "all" -> TextButton(onClick = { mode = "all"; resetScroll() }) { Text(s(R.string.vault_show_all)) }
                                onCreate != null -> Button(onClick = onCreate) {
                                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(s(R.string.new_entry))
                                }
                            }
                        }
                    }
                }
                items(shown, key = { it.id }, contentType = { "entry" }) { entry ->
                    VaultEntryCard(
                        entry = entry,
                        iconImages = iconImages,
                        onClick = { focusManager.clearFocus(); onOpen(entry) },
                    )
                }
            }
        }
    }
    if (filtersOpen) VaultFiltersSheet(
        selectedKind = kind,
        selectedFolder = folderFilter,
        folders = folders,
        folderCounts = folderCounts,
        onDismiss = { filtersOpen = false },
        onApply = { nextKind, nextFolder ->
            kind = nextKind
            folderFilter = nextFolder
            filtersOpen = false
            resetScroll()
        },
    )
}

@Composable
private fun VaultSearchBar(
    value: String,
    activeFilterCount: Int,
    onValueChange: (String) -> Unit,
    onOpenFilters: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).height(52.dp),
            shape = RoundedCornerShape(14.dp),
            textStyle = MaterialTheme.typography.bodyLarge,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                focusManager.clearFocus()
            }),
            placeholder = {
                Text(
                    s(R.string.vault_search_hint),
                    color = extended.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = extended.textSecondary)
            },
            trailingIcon = if (value.isNotEmpty()) {
                {
                    IconButton(onClick = { onValueChange("") }) {
                        Icon(Icons.Outlined.Close, s(R.string.clear_search), tint = extended.textSecondary)
                    }
                }
            } else null,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = extended.accent,
                unfocusedBorderColor = extended.cardBorder,
                focusedContainerColor = extended.cardBackground,
                unfocusedContainerColor = extended.cardBackground,
                focusedTextColor = extended.textPrimary,
                unfocusedTextColor = extended.textPrimary,
                cursorColor = extended.accent,
            ),
        )
        IconButton(onClick = onOpenFilters, modifier = Modifier.size(48.dp)) {
            BadgedBox(
                badge = {
                    if (activeFilterCount > 0) Badge { Text("$activeFilterCount") }
                },
            ) {
                Icon(
                    Icons.Outlined.Tune,
                    contentDescription = if (activeFilterCount > 0) {
                        s(R.string.vault_filters_count, activeFilterCount)
                    } else s(R.string.vault_filters),
                    tint = extended.textPrimary,
                )
            }
        }
    }
}

@Composable
private fun VaultScopeSelector(
    selectedMode: String,
    trashCount: Int,
    onSelect: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            Triple("all", s(R.string.all_entries), Icons.Outlined.Inventory2),
            Triple("favorites", s(R.string.favorites), Icons.Outlined.StarOutline),
            Triple("trash", s(R.string.vault_trash_count, trashCount), Icons.Outlined.DeleteOutline),
        ).forEach { (id, label, icon) ->
            VaultScopeChip(
                selected = selectedMode == id,
                onClick = { onSelect(id) },
                label = label,
                icon = icon,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VaultScopeChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val extended = LocalKryptoColors.current
    val contentColor = if (selected) extended.chipSelectedText else extended.textPrimary
    Surface(
        onClick = onClick,
        modifier = modifier.height(40.dp).semantics { this.selected = selected },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) extended.chipSelectedBackground else Color.Transparent,
        border = BorderStroke(1.dp, if (selected) extended.chipSelectedBackground else extended.cardBorder),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 5.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(16.dp), tint = if (selected) contentColor else extended.accent)
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VaultFolderTags(
    folders: List<List<String>>,
    folderCounts: Map<List<String>, Int>,
    selectedFolder: List<String>?,
    onSelect: (List<String>?) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaultFolderTag(
            label = s(R.string.vault_all_folders_short),
            count = null,
            selected = selectedFolder == null,
            icon = Icons.Outlined.FolderOpen,
            onClick = { onSelect(null) },
        )
        if (folderCounts.containsKey(emptyList()) || selectedFolder?.isEmpty() == true) {
            VaultFolderTag(
                label = s(R.string.no_folder),
                count = folderCounts[emptyList()] ?: 0,
                selected = selectedFolder?.isEmpty() == true,
                icon = Icons.Outlined.Folder,
                onClick = { onSelect(if (selectedFolder?.isEmpty() == true) null else emptyList()) },
            )
        }
        folders.forEach { path ->
            VaultFolderTag(
                label = path.joinToString(" / "),
                count = folderCounts[path] ?: 0,
                selected = selectedFolder == path,
                icon = Icons.Outlined.Folder,
                onClick = { onSelect(if (selectedFolder == path) null else path) },
            )
        }
    }
}

@Composable
private fun VaultFolderTag(
    label: String,
    count: Int?,
    selected: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    val contentColor = if (selected) extended.chipSelectedText else extended.textPrimary
    Surface(
        onClick = onClick,
        modifier = Modifier.height(36.dp).semantics { this.selected = selected },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) extended.chipSelectedBackground else extended.cardBackground,
        border = BorderStroke(1.dp, if (selected) extended.chipSelectedBackground else extended.cardBorder),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, Modifier.size(15.dp), tint = if (selected) contentColor else extended.accent)
            Text(
                label,
                Modifier.widthIn(max = 180.dp),
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count != null) Surface(
                shape = RoundedCornerShape(6.dp),
                color = contentColor.copy(alpha = 0.10f),
            ) {
                Text(
                    "$count",
                    Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    color = if (selected) contentColor else extended.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun VaultActiveFilterTags(
    kind: EntryKind?,
    folder: List<String>?,
    onClearKind: () -> Unit,
    onClearFolder: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        kind?.let { current ->
            InputChip(
                selected = true,
                onClick = onClearKind,
                label = { Text(s(current.title), style = MaterialTheme.typography.labelMedium) },
                leadingIcon = { Icon(current.icon, null, Modifier.size(16.dp)) },
                trailingIcon = { Icon(Icons.Outlined.Close, s(R.string.vault_remove_kind_filter), Modifier.size(16.dp)) },
                modifier = Modifier.height(36.dp),
            )
        }
        folder?.let { path ->
            InputChip(
                selected = true,
                onClick = onClearFolder,
                label = {
                    Text(
                        path.joinToString(" / ").ifEmpty { s(R.string.no_folder) },
                        Modifier.widthIn(max = 200.dp),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(Icons.Outlined.Folder, null, Modifier.size(16.dp)) },
                trailingIcon = { Icon(Icons.Outlined.Close, s(R.string.vault_remove_folder_filter), Modifier.size(16.dp)) },
                modifier = Modifier.height(36.dp),
            )
        }
    }
}

@Composable
private fun VaultEntryCard(
    entry: LocalVaultEntry,
    iconImages: Map<String, android.graphics.Bitmap>,
    onClick: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = extended.cardBackground,
        border = BorderStroke(1.dp, extended.cardBorder),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EntryBadge(
                entry.badgeKind,
                appearance = entry.badgeAppearance(iconImages),
                title = entry.title,
                size = 44.dp,
                radius = 12.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = extended.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.subtitle.isNotBlank() || entry.folder.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (entry.subtitle.isNotBlank()) Text(
                            entry.subtitle,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = extended.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        ) else Spacer(Modifier.weight(1f))
                        if (entry.folder.isNotEmpty()) VaultEntryFolderTag(entry.folder.joinToString(" / "))
                    }
                }
            }
            if (entry.hasConflict || entry.favorite) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (entry.hasConflict) Icon(
                    Icons.Outlined.WarningAmber,
                    s(R.string.vault_conflict),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                if (entry.favorite) Icon(
                    Icons.Outlined.Star,
                    s(R.string.favorites),
                    tint = extended.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun VaultEntryFolderTag(path: String) {
    val extended = LocalKryptoColors.current
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = extended.chipSelectedBackground.copy(alpha = 0.65f),
    ) {
        Row(
            Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(Icons.Outlined.Folder, null, Modifier.size(12.dp), tint = extended.chipSelectedText)
            Text(
                path,
                Modifier.widthIn(max = 120.dp),
                color = extended.chipSelectedText,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Full-page detail of one real entry with copy, reveal, favorite, edit and trash actions. */
@Composable
fun RealEntryDetail(
    entry: LocalVaultEntry,
    busy: Boolean,
    error: String?,
    onEdit: () -> Unit,
    onSave: (LocalVaultEntry) -> Unit,
    iconImages: Map<String, android.graphics.Bitmap> = emptyMap(),
    /** False when this phone does not hold the key the entry is sealed to. */
    canEdit: Boolean = true,
    notify: (String) -> Unit = {},
) {
    val extended = LocalKryptoColors.current
    var confirmTrash by remember { mutableStateOf(false) }
    PageBody {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            EntryBadge(
                entry.badgeKind,
                appearance = entry.badgeAppearance(iconImages),
                title = entry.title,
                size = 56.dp,
            )
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = extended.textPrimary)
            }
            IconButton(
                onClick = { onSave(entry.withFavorite(!entry.favorite)) },
                enabled = !busy && canEdit && entry.isEditable,
            ) {
                Icon(
                    if (entry.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (entry.favorite) "Quitar de favoritos" else "Añadir a favoritos",
                    tint = extended.accent,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(
                text = entry.folder.joinToString(" / ").ifEmpty { s(R.string.no_folder) },
                icon = Icons.Outlined.Folder,
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            entry.hasConflict -> InfoCard("Este elemento se editó a la vez en dos dispositivos. Se conservan ambas versiones; resuélvelo en Desktop.", warning = true)
            !entry.contentSupported -> InfoCard("Este elemento tiene campos que Android aún no puede mostrar ni editar. Se conserva intacto y puedes abrirlo en Desktop.")
        }
        if (!canEdit) InfoCard("Este teléfono no tiene la clave necesaria para guardar cambios en este elemento.")
        else if (entry.isEditable && entry.kind == LocalEntryKind.SSH_KEY) {
            InfoCard("La clave SSH se importa en Desktop; aquí puedes cambiar el usuario, los hosts y las notas.")
        }
        if (entry.kind == LocalEntryKind.LOGIN) {
            SecretValueCard("Usuario", entry.username, notify = notify)
            SecretValueCard("Contraseña", entry.password, secret = true, notify = notify)
            (entry.content as? EntryContent.Login)?.totp?.let { TotpCodeCard(it, notify) }
            entry.urls.forEach { SecretValueCard("Sitio web", it, notify = notify) }
        } else if (entry.kind == LocalEntryKind.NOTE) {
            SectionTitle("Contenido")
            KryptoCard {
                if (entry.value.isBlank()) {
                    Text("Esta nota no tiene contenido.", color = extended.textSecondary)
                } else {
                    MarkdownPreview(entry.value)
                }
            }
        } else if (entry.kind == LocalEntryKind.TOTP) {
            (entry.content as? EntryContent.Totp)?.let { TotpCodeCard(it.config, notify) }
        } else {
            entry.content?.displayRows()?.forEach { SecretValueCard(it.label, it.value, it.secret, it.multiline, notify) }
        }
        if (entry.notes.isNotBlank()) {
            SectionTitle("Notas adicionales")
            KryptoCard { MarkdownPreview(entry.notes) }
        }
        PrimaryButton(s(R.string.edit_entry), Icons.Outlined.Edit,
            enabled = !busy && canEdit && entry.isEditable && entry.kind != LocalEntryKind.UNSUPPORTED, onClick = onEdit)
        if (entry.trashed) {
            PrimaryButton(s(R.string.restore_entry), Icons.Outlined.RestoreFromTrash, enabled = !busy && canEdit && entry.isEditable) {
                onSave(entry.withTrash(false))
            }
        } else TextButton(
            onClick = { confirmTrash = true },
            enabled = !busy && canEdit && entry.isEditable,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(
                s(R.string.move_to_trash),
                color = Color(0xFFEF4444),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    if (confirmTrash) ConfirmDialog(
        "Mover a la papelera",
        "El elemento irá a la papelera en este teléfono y en Desktop. Puedes restaurarlo después.",
        "Mover",
        onDismiss = { confirmTrash = false },
        onConfirm = { confirmTrash = false; onSave(entry.withTrash(true)) },
    )
}

/** Live TOTP code for a stored configuration; the secret itself is never displayed. */
@Composable
private fun TotpCodeCard(config: TotpConfig, notify: (String) -> Unit) {
    val extended = LocalKryptoColors.current
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(config) {
        while (true) {
            now = System.currentTimeMillis() / 1000
            delay(1000)
        }
    }
    val snapshot = remember(config, now) { TotpGenerator.generate(config, now) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = extended.totpCardBackground,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                config.issuer?.takeIf { it.isNotBlank() } ?: "Código de verificación",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = extended.textSecondary,
            )
            config.account?.takeIf { it.isNotBlank() }?.let {
                Text(it, fontSize = 13.sp, color = extended.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (snapshot == null) {
                Text("No se pudo generar el código TOTP.", color = MaterialTheme.colorScheme.error)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        snapshot.current,
                        modifier = Modifier.weight(1f),
                        fontSize = 34.sp,
                        letterSpacing = 2.sp,
                        fontFamily = FontFamily.Monospace,
                        color = extended.textPrimary,
                    )
                    IconButton(
                        onClick = {
                            SensitiveClipboard.copy(context, snapshot.current, ClipboardCleanupPreferences.getSeconds(context))
                            notify("Código copiado al portapapeles")
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copiar código de verificación", tint = extended.textPrimary)
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(extended.textPrimary.copy(alpha = 0.12f), RoundedCornerShape(2.dp)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth((snapshot.remainingSeconds.toFloat() / snapshot.period).coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .background(extended.accent, RoundedCornerShape(2.dp)),
                    )
                }
                Text(
                    "Se renueva en ${snapshot.remainingSeconds} s",
                    fontSize = 12.sp,
                    color = extended.textSecondary,
                )
            }
        }
    }
}

/** Value row with a real sensitive copy that clears after the user's cleanup delay. */
@Composable
private fun SecretValueCard(
    label: String, value: String, secret: Boolean = false, multiline: Boolean = false,
    notify: (String) -> Unit = {},
) {
    val extended = LocalKryptoColors.current
    val context = LocalContext.current
    var visible by remember(value) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = extended.cardBackground,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = extended.textSecondary)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (secret && !visible) "••••••••••••" else value.ifEmpty { "—" },
                    fontSize = 16.sp,
                    color = extended.textPrimary,
                    fontFamily = if (secret || multiline) FontFamily.Monospace else FontFamily.Default,
                )
            }
            if (secret) IconButton(onClick = { visible = !visible }, modifier = Modifier.size(48.dp)) {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (visible) "Ocultar $label" else "Mostrar $label",
                    tint = extended.textPrimary,
                )
            }
            if (value.isNotEmpty()) IconButton(
                onClick = {
                    SensitiveClipboard.copy(context, value, ClipboardCleanupPreferences.getSeconds(context))
                    notify("$label copiado al portapapeles")
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "Copiar $label", tint = extended.textPrimary)
            }
        }
    }
}
