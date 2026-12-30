package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.kryptopass.android.vault.LocalFolder
import org.kryptopass.android.vault.LocalVaultEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderManager(
    folders: List<LocalFolder>,
    entries: List<LocalVaultEntry>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (List<String>) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = { Text("Carpetas") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Volver a la bóveda")
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = KryptoSpacing.page, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text("Organiza y encuentra tus elementos por carpeta.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    FilledTonalButton(onClick = onCreate, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.CreateNewFolder, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Nueva carpeta")
                    }
                }
                if (folders.isEmpty()) {
                    item {
                        EmptyState(title = "Aún no hay carpetas", message = "Crea una carpeta para organizar tus elementos.", icon = Icons.Outlined.FolderOpen, iconSize = 48.dp)
                    }
                } else {
                    item { Text("Tus carpetas", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
                    items(folders.sortedBy { it.path.joinToString(" / ").lowercase() }, key = { it.id }) { folder ->
                        val count = entries.count { !it.isTombstone && !it.trashed && it.folder == folder.path }
                        ElevatedCard(onClick = { onOpen(folder.path) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            ListItem(
                                headlineContent = { Text(folder.path.lastOrNull().orEmpty()) },
                                supportingContent = { Text(buildString {
                                    if (folder.path.size > 1) append(folder.path.dropLast(1).joinToString(" / ") + " · ")
                                    append(if (count == 1) "1 elemento" else "$count elementos")
                                }) },
                                leadingContent = { Icon(Icons.Outlined.FolderOpen, null) },
                                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = "Ver elementos") },
                            )
                        }
                    }
                }
                item {
                    Text("En Android aún no se pueden renombrar ni mover carpetas.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}
