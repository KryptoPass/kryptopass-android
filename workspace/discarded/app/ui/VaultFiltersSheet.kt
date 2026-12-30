package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource as s
import org.kryptopass.android.R

/** Draft selections stay local until Apply; dismissing leaves the current list untouched. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun VaultFiltersSheet(
    selectedKind: EntryKind?,
    selectedFolder: List<String>?,
    folders: List<List<String>>,
    folderCounts: Map<List<String>, Int>,
    onDismiss: () -> Unit,
    onApply: (EntryKind?, List<String>?) -> Unit,
) {
    var kind by remember { mutableStateOf(selectedKind) }
    var folder by remember { mutableStateOf(selectedFolder) }
    var folderSearch by remember { mutableStateOf("") }
    val matchingFolders = remember(folders, folderSearch) {
        val term = folderSearch.trim()
        folders.filter { path -> path.joinToString(" / ").contains(term, ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // M3 1.4 consumes top insets from the animated sheet offset. Keep the
        // top safety space outside the draggable surface so its measured height
        // and expanded anchor cannot feed back into a fast upward fling.
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        contentWindowInsets = {
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    s(R.string.vault_filter_title),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = s(R.string.close))
                }
            }
            Text(
                s(R.string.vault_filter_hint),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(
                Modifier.weight(1f, fill = false).selectableGroup(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    SectionTitle(s(R.string.vault_filter_kind))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = kind == null,
                            onClick = { kind = null },
                            label = { Text(s(R.string.vault_all_kinds)) },
                            modifier = Modifier.height(40.dp),
                        )
                        EntryKind.entries.forEach { option ->
                            FilterChip(
                                selected = kind == option,
                                onClick = { kind = if (kind == option) null else option },
                                label = { Text(s(option.title)) },
                                leadingIcon = { Icon(option.icon, null, Modifier.size(18.dp)) },
                                modifier = Modifier.height(40.dp),
                            )
                        }
                    }
                }
                item {
                    SectionTitle(s(R.string.folders))
                    SearchField(
                        value = folderSearch,
                        placeholder = s(R.string.vault_search_folders),
                        onValue = { folderSearch = it },
                    )
                }
                item {
                    Column {
                        FolderFilterOption(
                            title = s(R.string.vault_all_folders),
                            selected = folder == null,
                            onClick = { folder = null },
                        )
                        FolderFilterOption(
                            title = s(R.string.no_folder),
                            count = folderCounts[emptyList()] ?: 0,
                            selected = folder == emptyList<String>(),
                            onClick = { folder = emptyList() },
                        )
                    }
                }
                items(matchingFolders, key = { path -> path.joinToString("") { "${it.length}:$it" } }) { path ->
                    FolderFilterOption(
                        title = path.last(),
                        subtitle = path.dropLast(1).takeIf { it.isNotEmpty() }?.joinToString(" / "),
                        count = folderCounts[path] ?: 0,
                        selected = folder == path,
                        onClick = { folder = path },
                    )
                }
                if (matchingFolders.isEmpty() && folderSearch.isNotBlank()) {
                    item {
                        Text(
                            s(R.string.vault_no_folders_found),
                            Modifier.padding(vertical = 16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    onClick = { kind = null; folder = null },
                    enabled = kind != null || folder != null,
                    modifier = Modifier.weight(1f),
                ) { Text(s(R.string.clear_filters)) }
                KryptoButton(s(R.string.vault_apply_filters), Icons.Outlined.Check, modifier = Modifier.weight(1f), kind = ButtonKind.Primary, onClick = { onApply(kind, folder) })
            }
        }
    }
}

@Composable
private fun FolderFilterOption(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    count: Int? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let {
                Text(
                    it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        count?.let {
            Text("$it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
