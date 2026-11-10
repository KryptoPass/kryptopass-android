@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CallMerge
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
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
import org.kryptopass.android.vault.WifiQr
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
    get() {
        if (hasConflict) return "Conflicto: ambas versiones conservadas"
        if (!isEditable) return "Solo lectura en Android"
        val template = content as? EntryContent.Templated
        fun field(name: String): String {
            val value = template ?: return ""
            val declared = org.kryptopass.android.vault.TemplateRules.library.template(value.template)?.field(name)
            return if (declared != null && !declared.concealed) value.text(name).trim() else ""
        }
        fun first(vararg values: String?) = values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
        val detail = when (kind) {
            LocalEntryKind.LOGIN -> first(username, urls.firstNotNullOfOrNull { url ->
                runCatching {
                    val uri = android.net.Uri.parse(url)
                    if (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) uri.host else null
                }.getOrNull()
            })
            LocalEntryKind.CARD -> first((content as? EntryContent.Card)?.holder, field("holder"))
            LocalEntryKind.TOTP -> first((content as? EntryContent.Totp)?.config?.account, field("account"), (content as? EntryContent.Totp)?.config?.issuer, field("issuer"))
            LocalEntryKind.IDENTITY -> first(
                (content as? EntryContent.Identity)?.let { listOf(it.firstName, it.lastName).filter(String::isNotBlank).joinToString(" ") },
                listOf(field("first-name"), field("last-name")).filter(String::isNotBlank).joinToString(" "),
                (content as? EntryContent.Identity)?.emails?.firstOrNull(), field("email"),
            )
            LocalEntryKind.WIFI -> first((content as? EntryContent.Wifi)?.ssid, field("ssid"))
            LocalEntryKind.LICENSE -> first((content as? EntryContent.License)?.product, field("product"), (content as? EntryContent.License)?.holder, field("licensed-to"))
            LocalEntryKind.SSH_KEY -> first((content as? EntryContent.SshKey)?.user, field("user"), (content as? EntryContent.SshKey)?.algorithm)
            else -> ""
        }
        if (detail.isNotBlank() && !detail.equals(title.trim(), ignoreCase = true)) return detail
        return when (kind) {
            LocalEntryKind.LOGIN -> "Inicio de sesión"
            LocalEntryKind.NOTE -> "Nota"
            LocalEntryKind.CARD -> "Tarjeta"
            LocalEntryKind.TOTP -> "Código TOTP"
            LocalEntryKind.IDENTITY -> "Identidad"
            LocalEntryKind.WIFI -> "Red Wi-Fi"
            LocalEntryKind.LICENSE -> "Licencia"
            LocalEntryKind.SSH_KEY -> "Clave SSH"
            else -> "Personalizado"
        }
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

/** Vault browser with a fixed search/scopes header and a grouped, lazy entry list. */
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
    folderPaths: List<List<String>> = emptyList(),
    recovered: Boolean = false,
    onOpenPrimary: (() -> Unit)? = null,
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
    val folders = remember(live, folderPaths) {
        (folderPaths + live.flatMap { entry -> entry.folder.indices.map { entry.folder.take(it + 1) } })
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
    val folderFilterTag = folderFilter?.takeIf { folders.isEmpty() || (it.isNotEmpty() && it !in folders) }
    val hasFilters = term.isNotEmpty() || activeFilterCount > 0

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            if (recovered) {
                InlineMessage("Bóveda restaurada independiente. La sincronización sigue usando la bóveda principal.")
                if (onOpenPrimary != null) TextButton(onClick = onOpenPrimary, enabled = !busy) { Text("Volver a la bóveda principal") }
            }
            VaultSearchBar(
                value = search,
                activeFilterCount = activeFilterCount,
                onValueChange = { search = it; resetScroll() },
                onOpenFilters = { focusManager.clearFocus(); filtersOpen = true },
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!keyboardVisible) {
                Box(Modifier.padding(start = KryptoSpacing.page, end = KryptoSpacing.page, top = 16.dp, bottom = 8.dp)) {
                    VaultScopeSelector(
                        selectedMode = mode,
                        trashCount = trashCount,
                        onSelect = { mode = it; resetScroll() },
                    )
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = listState.scroll,
                contentPadding = PaddingValues(
                    start = KryptoSpacing.page, end = KryptoSpacing.page,
                    bottom = KryptoSpacing.fabClearance,
                ),
            ) {
                if (!keyboardVisible) {
                    if (folders.isNotEmpty()) item(key = "vault-folder-tags") {
                        Box(Modifier.padding(bottom = 4.dp)) {
                            VaultFolderTags(
                                folders = folders,
                                folderCounts = folderCounts,
                                selectedFolder = folderFilter,
                                onSelect = { folderFilter = it; resetScroll() },
                            )
                        }
                    }
                    if (kind != null || folderFilterTag != null) item(key = "vault-active-filters") {
                        Box(Modifier.padding(bottom = 4.dp)) {
                            VaultActiveFilterTags(
                                kind = kind,
                                folder = folderFilterTag,
                                onClearKind = { kind = null; resetScroll() },
                                onClearFolder = { folderFilter = null; resetScroll() },
                            )
                        }
                    }
                }
                if (shown.isNotEmpty() || hasFilters || mode != "all" || busy || error != null || unsupportedCount > 0) item(key = "vault-summary") {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(min = 56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                s(when {
                                    hasFilters -> R.string.vault_results_title
                                    mode == "favorites" -> R.string.favorites
                                    mode == "trash" -> R.string.vault_trash_short
                                    else -> R.string.vault_elements_title
                                }),
                                Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = extended.textPrimary,
                            )
                            Text(
                                quantityStringResource(R.plurals.entry_count, shown.size, shown.size),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodySmall,
                                color = extended.textSecondary,
                            )
                        }
                        if (shown.size > 1) Box {
                            IconButton(
                                onClick = { sortMenuOpen = true },
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.Sort,
                                    s(R.string.vault_sort_action, s(if (sortByName) R.string.vault_sort_by_name else R.string.vault_sort_original)),
                                    tint = extended.textSecondary,
                                )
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
                    Box(Modifier.padding(bottom = KryptoSpacing.gap)) {
                        InlineMessage(quantityStringResource(R.plurals.vault_unsupported_count, unsupportedCount, unsupportedCount))
                    }
                }
                if (error != null && shown.isNotEmpty()) item {
                    Box(Modifier.padding(bottom = KryptoSpacing.gap)) { InlineMessage(error, kind = MessageKind.Error) }
                }
                if (shown.isEmpty()) item {
                    val failed = error != null
                    val centerEmptyVault = !busy && !failed && !hasFilters && mode == "all" &&
                        folders.isEmpty() && unsupportedCount == 0 && !keyboardVisible
                    Box(
                        modifier = if (centerEmptyVault) Modifier.fillParentMaxHeight().fillMaxWidth() else Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                    EmptyState(
                        title = s(when {
                            busy -> R.string.vault_loading
                            failed -> R.string.error_title
                            hasFilters -> R.string.vault_no_results
                            mode == "trash" -> R.string.vault_trash_empty
                            mode == "favorites" -> R.string.vault_favorites_empty
                            else -> R.string.vault_empty_title
                        }),
                        message = error ?: s(when {
                            busy -> R.string.vault_loading_hint
                            hasFilters -> R.string.vault_no_results_hint
                            mode == "trash" -> R.string.vault_trash_empty_hint
                            mode == "favorites" -> R.string.vault_favorites_empty_hint
                            else -> R.string.vault_empty_hint
                        }),
                        icon = when {
                            failed -> Icons.Outlined.ErrorOutline
                            hasFilters -> Icons.Outlined.SearchOff
                            mode == "trash" -> Icons.Outlined.DeleteOutline
                            mode == "favorites" -> Icons.Outlined.StarOutline
                            else -> Icons.Outlined.Inventory2
                        },
                        busy = busy,
                        error = failed,
                        contentSpacing = 12.dp,
                        iconSize = 48.dp,
                        titleStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                        action = if (busy || failed) null else when {
                            hasFilters -> EmptyStateAction(s(R.string.vault_clear_search_filters), Icons.Outlined.FilterAltOff, primary = true, onClick = ::clearFilters)
                            mode != "all" -> EmptyStateAction(s(R.string.vault_show_all), Icons.Outlined.Apps, primary = true, onClick = { mode = "all"; resetScroll() })
                            else -> null
                        },
                    )
                    }
                }
                itemsIndexed(shown, key = { _, entry -> entry.id }, contentType = { _, _ -> "entry" }) { index, entry ->
                    VaultEntryCard(
                        entry = entry,
                        iconImages = iconImages,
                        first = index == 0,
                        last = index == shown.lastIndex,
                        showFolder = folderFilter == null,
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
    val searchDescription = s(R.string.vault_search_hint)
    val largeText = LocalDensity.current.fontScale > 1.2f
    Box(Modifier.fillMaxWidth().padding(horizontal = KryptoSpacing.page).padding(top = 4.dp)) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { contentDescription = searchDescription },
            shape = RoundedCornerShape(18.dp),
            textStyle = MaterialTheme.typography.bodyLarge,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                focusManager.clearFocus()
            }),
            placeholder = {
                Text(
                    s(if (largeText) R.string.search else R.string.vault_search_placeholder),
                    color = extended.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = extended.textSecondary)
            },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value.isNotEmpty()) IconButton(onClick = { onValueChange("") }) {
                        Icon(Icons.Outlined.Close, s(R.string.clear_search), Modifier.size(20.dp), tint = extended.textSecondary)
                    }
                    IconButton(onClick = onOpenFilters) {
                        BadgedBox(badge = { if (activeFilterCount > 0) Badge { Text("$activeFilterCount") } }) {
                            Icon(
                                Icons.Outlined.Tune,
                                contentDescription = if (activeFilterCount > 0) s(R.string.vault_filters_count, activeFilterCount) else s(R.string.vault_filters),
                                modifier = Modifier.size(20.dp),
                                tint = if (activeFilterCount > 0) extended.accent else extended.textSecondary,
                            )
                        }
                    }
                }
            },
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedContainerColor = extended.cardBackgroundPressed,
                unfocusedContainerColor = extended.cardBackground,
                focusedTextColor = extended.textPrimary,
                unfocusedTextColor = extended.textPrimary,
                cursorColor = extended.accent,
            ),
        )
    }
}

@Composable
private fun VaultScopeSelector(
    selectedMode: String,
    trashCount: Int,
    onSelect: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            "all" to s(R.string.all_entries),
            "favorites" to s(R.string.favorites),
            "trash" to if (trashCount > 0) s(R.string.vault_trash_count, trashCount) else s(R.string.vault_trash_short),
        ).forEach { (id, label) ->
            VaultFilterBadge(
                selected = selectedMode == id,
                onClick = { onSelect(id) },
                label = label,
                role = Role.Tab,
            )
        }
    }
}

/** Compact visual badges; foundation interactions retain the expanded minimum touch target. */
@Composable
private fun VaultFilterBadge(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    icon: ImageVector? = null,
    count: Int? = null,
    role: Role = Role.RadioButton,
    dismissLabel: String? = null,
) {
    val extended = LocalKryptoColors.current
    val contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else extended.textSecondary
    val shape = RoundedCornerShape(8.dp)
    Surface(
        modifier = Modifier.clip(shape).then(
            if (dismissLabel == null) Modifier.selectable(selected, role = role, onClick = onClick)
            else Modifier.clickable(onClickLabel = dismissLabel, role = Role.Button, onClick = onClick),
        ),
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else Color.Transparent,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else extended.cardBorder),
    ) {
        Row(
            Modifier.heightIn(min = 28.dp).padding(horizontal = 9.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(12.dp), tint = contentColor)
            Text(
                label,
                Modifier.widthIn(max = 180.dp),
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count != null) Text("$count", style = MaterialTheme.typography.labelSmall, color = contentColor)
            if (dismissLabel != null) Icon(Icons.Outlined.Close, null, Modifier.size(12.dp), tint = contentColor)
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
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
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
    VaultFilterBadge(selected = selected, onClick = onClick, label = label, icon = icon, count = count)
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
            VaultFilterBadge(
                selected = true,
                onClick = onClearKind,
                label = s(current.title),
                icon = current.icon,
                dismissLabel = s(R.string.vault_remove_kind_filter),
            )
        }
        folder?.let { path ->
            VaultFilterBadge(
                selected = true,
                onClick = onClearFolder,
                label = path.joinToString(" / ").ifEmpty { s(R.string.no_folder) },
                icon = Icons.Outlined.Folder,
                dismissLabel = s(R.string.vault_remove_folder_filter),
            )
        }
    }
}

@Composable
private fun VaultEntryCard(
    entry: LocalVaultEntry,
    iconImages: Map<String, android.graphics.Bitmap>,
    first: Boolean,
    last: Boolean,
    showFolder: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    val largeText = LocalDensity.current.fontScale > 1.2f
    val secondaryText = if (extended.isDark) lerp(extended.textSecondary, extended.textPrimary, 0.18f) else extended.textSecondary
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(
            topStart = if (first) 20.dp else 0.dp,
            topEnd = if (first) 20.dp else 0.dp,
            bottomStart = if (last) 20.dp else 0.dp,
            bottomEnd = if (last) 20.dp else 0.dp,
        ),
        color = extended.cardBackground,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (showFolder && entry.folder.isNotEmpty()) 88.dp else 72.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                EntryBadge(
                    entry.badgeKind,
                    appearance = entry.badgeAppearance(iconImages),
                    title = entry.title,
                    size = 40.dp,
                    radius = 12.dp,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = extended.textPrimary,
                        maxLines = if (largeText) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.subtitle.isNotBlank()) Text(
                        entry.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (entry.hasConflict) MaterialTheme.colorScheme.error else secondaryText,
                        maxLines = if (largeText) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showFolder && entry.folder.isNotEmpty()) VaultEntryFolderTag(entry.folder.joinToString(" / "), secondaryText)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (!last) HorizontalDivider(
                modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                color = lerp(extended.cardBackground, extended.textSecondary, if (extended.isDark) 0.24f else 0.18f),
            )
        }
    }
}

@Composable
private fun VaultEntryFolderTag(path: String, color: Color) {
    val description = s(R.string.vault_folder_path, path)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Outlined.Folder, null, Modifier.size(12.dp), tint = color)
        Text(
            path,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    onMove: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onResolveConflict: (() -> Unit)? = null,
    recovered: Boolean = false,
) {
    val extended = LocalKryptoColors.current
    var confirmTrash by remember { mutableStateOf(false) }
    var wifiQr by remember(entry.id, entry.content) { mutableStateOf<WifiQr.Result?>(null) }
    PageBody {
        if (recovered) InlineMessage("Bóveda restaurada independiente; sus cambios no se sincronizan.")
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
        error?.let { InlineMessage(it, kind = MessageKind.Error) }
        when {
            entry.hasConflict -> InlineMessage("Este elemento se editó a la vez en dos dispositivos. Se conservan ambas versiones.", kind = MessageKind.Warning)
            !entry.contentSupported -> InlineMessage("Este elemento tiene campos que Android aún no puede mostrar ni editar. Se conserva intacto y puedes abrirlo en Desktop.")
        }
        if (!canEdit) InlineMessage("Este teléfono no tiene la clave necesaria para guardar cambios en este elemento.")
        else if (entry.isEditable && entry.kind == LocalEntryKind.SSH_KEY) {
            InlineMessage("La clave SSH se importa en Desktop; aquí puedes cambiar el usuario, los hosts y las notas.")
        }
        if (entry.kind == LocalEntryKind.NOTE) {
            SectionTitle("Contenido")
            KryptoCard {
                if (entry.value.isBlank()) {
                    Text("Esta nota no tiene contenido.", color = extended.textSecondary)
                } else {
                    MarkdownPreview(entry.value)
                }
            }
        } else {
            val templated = entry.content as? EntryContent.Templated
            val totpField = when (entry.kind) {
                LocalEntryKind.LOGIN -> "totp"
                LocalEntryKind.TOTP -> "uri"
                else -> null
            }
            if (templated != null && totpField != null) {
                val config = try { org.kryptopass.android.vault.TotpInput.parse(templated.text(totpField)) }
                    catch (_: org.kryptopass.android.vault.TotpInputException) { null }
                config?.let { TotpCodeCard(it, notify) }
            }
            entry.content?.displayRows()?.forEach { SecretValueCard(it.label, it.value, it.secret, it.multiline, notify) }
        }
        if (entry.kind == LocalEntryKind.WIFI) {
            val wifi = entry.content as? EntryContent.Templated
            if (wifi != null) TextButton(onClick = { wifiQr = WifiQr.payload(wifi) }) {
                Icon(Icons.Outlined.QrCode2, null)
                Spacer(Modifier.width(8.dp))
                Text("Mostrar QR de Wi-Fi")
            }
        }
        if (entry.notes.isNotBlank()) {
            SectionTitle("Notas adicionales")
            KryptoCard { MarkdownPreview(entry.notes) }
        }
        KryptoButton(s(R.string.edit_entry), Icons.Outlined.Edit,
            enabled = !busy && canEdit && entry.isEditable && entry.kind != LocalEntryKind.UNSUPPORTED, onClick = onEdit,
            kind = ButtonKind.Primary,
        )
        if (onMove != null) TextButton(onClick = onMove, enabled = !busy && canEdit && entry.isEditable) {
            Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null)
            Spacer(Modifier.width(8.dp))
            Text("Mover a otra carpeta")
        }
        if (onHistory != null) TextButton(onClick = onHistory, enabled = !busy && entry.contentSupported) {
            Icon(Icons.Outlined.History, null)
            Spacer(Modifier.width(8.dp))
            Text("Historial de versiones")
        }
        if (entry.hasConflict && onResolveConflict != null) TextButton(onClick = onResolveConflict, enabled = !busy && canEdit && entry.contentSupported) {
            Icon(Icons.AutoMirrored.Outlined.CallMerge, null)
            Spacer(Modifier.width(8.dp))
            Text("Resolver conflicto")
        }
        if (entry.trashed) {
            KryptoButton(s(R.string.restore_entry), Icons.Outlined.RestoreFromTrash, enabled = !busy && canEdit && entry.isEditable, kind = ButtonKind.Primary) {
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
    wifiQr?.let { result ->
        when (result) {
            is WifiQr.Result.Ready -> WifiQrDialog(result.payload) { wifiQr = null }
            is WifiQr.Result.Unavailable -> AlertDialog(
                onDismissRequest = { wifiQr = null }, title = { Text("QR de Wi-Fi no disponible") },
                text = { Text(result.reason) },
                confirmButton = { TextButton(onClick = { wifiQr = null }) { Text("Cerrar") } },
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

@Composable
private fun WifiQrDialog(payload: String, onDismiss: () -> Unit) {
    val qr = remember(payload) { runCatching { io.nayuki.qrcodegen.QrCode.encodeText(payload, io.nayuki.qrcodegen.QrCode.Ecc.MEDIUM) }.getOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("QR de Wi-Fi") },
        text = {
            if (qr == null) Text("No se pudo generar el código; comprueba el tamaño de los datos de la red.")
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Escanea el código para conectarte a esta red.")
                Spacer(Modifier.height(16.dp))
                Canvas(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White)) {
                    val cell = size.minDimension / (qr.size + 8)
                    for (y in 0 until qr.size) for (x in 0 until qr.size) {
                        if (qr.getModule(x, y)) drawRect(
                            Color.Black, topLeft = Offset((x + 4) * cell, (y + 4) * cell),
                            size = Size(cell + 0.5f, cell + 0.5f),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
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
    KryptoCard(containerColor = extended.totpCardBackground) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
internal fun SecretValueCard(
    label: String, value: String, secret: Boolean = false, multiline: Boolean = false,
    notify: (String) -> Unit = {},
) {
    val extended = LocalKryptoColors.current
    val context = LocalContext.current
    var visible by remember(value) { mutableStateOf(false) }
    KryptoCard(contentPadding = FieldCardPadding) {
        Row(
            Modifier.fillMaxWidth(),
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
