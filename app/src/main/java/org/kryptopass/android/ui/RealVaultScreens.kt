@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import org.kryptopass.android.R
import org.kryptopass.android.security.ClipboardCleanupPreferences
import org.kryptopass.android.security.SensitiveClipboard
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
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
        kind == LocalEntryKind.LOGIN -> username.ifBlank { urls.firstOrNull().orEmpty() }.ifBlank { "Acceso" }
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
class RealVaultListState {
    val scroll = LazyListState()
    val search = mutableStateOf("")
    val sortByName = mutableStateOf(false)
    val mode = mutableStateOf("all")
    val kind = mutableStateOf<EntryKind?>(null)
    val folderFilter = mutableStateOf<List<String>?>(null)
}

@Composable
fun rememberRealVaultListState(): RealVaultListState = remember { RealVaultListState() }

/** Searchable list of the unlocked vault, styled like the original vault screen. */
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
) {
    val extended = LocalKryptoColors.current
    var search by listState.search
    var sortByName by listState.sortByName
    var mode by listState.mode
    var kind by listState.kind
    var folderFilter by listState.folderFilter

    // Sync tombstones are history, not items: Desktop does not list them either.
    val live = remember(entries) { entries.filter { !it.isTombstone } }
    val term = search.trim().lowercase()
    // Include ancestors so nested folders remain discoverable without direct items in their parent.
    val folders = remember(live) {
        live.flatMap { entry -> entry.folder.indices.map { entry.folder.subList(0, it + 1) } }
            .distinct()
            .sortedBy { it.joinToString(" / ").lowercase() }
    }
    // Count direct items for each exact folder path in the selected scope.
    val folderCounts = remember(live, mode) {
        val counts = HashMap<List<String>, Int>()
        live.filter { e ->
            when (mode) {
                "trash" -> e.trashed
                "favorites" -> e.favorite && !e.trashed
                else -> !e.trashed
            }
        }.forEach { e ->
            if (e.folder.isNotEmpty()) counts.merge(e.folder, 1, Int::plus)
        }
        counts
    }
    val shown = remember(live, term, mode, kind, sortByName, folderFilter) {
        val matching = live.filter { e ->
            val inScope = when (mode) {
                "trash" -> e.trashed
                "favorites" -> e.favorite && !e.trashed
                else -> !e.trashed
            }
            val kindMatch = kind == null || e.badgeKind == kind
            val termMatch = term.isEmpty() ||
                e.title.lowercase().contains(term) ||
                (e.kind == LocalEntryKind.LOGIN && (e.username.lowercase().contains(term) ||
                    e.urls.any { it.lowercase().contains(term) }))
            val folderMatch = folderFilter?.let { path ->
                e.folder == path
            } ?: true
            inScope && kindMatch && termMatch && folderMatch
        }
        if (sortByName) matching.sortedBy { it.title.lowercase() } else matching
    }
    val trashCount = remember(live) { live.count { it.trashed } }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState.scroll,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SearchHeaderSection(
                title = "Todo lo importante, a mano",
                subtitle = "Organiza tus accesos, notas y documentos.",
                search = search,
                onSearchChange = { search = it },
                searchPlaceholder = "Buscar",
            ) {
                KryptoFilterChip(selected = mode == "all" && folderFilter == null,
                    onClick = { mode = "all"; folderFilter = null }, label = "Todos")
                KryptoFilterChip(
                    selected = mode == "favorites", onClick = { mode = "favorites" },
                    label = "Favoritos", icon = Icons.Outlined.StarOutline,
                )
                KryptoFilterChip(
                    selected = mode == "trash", onClick = { mode = "trash" },
                    label = "Papelera ($trashCount)", icon = Icons.Outlined.DeleteOutline,
                )
                folders.forEach { path ->
                    KryptoFilterChip(
                        selected = folderFilter == path,
                        onClick = { folderFilter = path },
                        label = "${path.joinToString(" / ")} (${folderCounts[path] ?: 0})",
                        icon = Icons.Outlined.Folder,
                    )
                }
            }
        }
        error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        item {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (shown.size == 1) "1 elemento" else "${shown.size} elementos",
                    Modifier.weight(1f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = extended.textPrimary,
                )
                TextButton(onClick = { sortByName = !sortByName }) {
                    Icon(Icons.AutoMirrored.Outlined.Sort, null, Modifier.size(18.dp), tint = extended.accent)
                    Spacer(Modifier.width(6.dp))
                    Text(if (sortByName) "Nombre" else "Recientes", fontSize = 14.sp, color = extended.accent)
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryKind.entries.forEach { item ->
                    KryptoFilterChip(
                        selected = kind == item,
                        onClick = { kind = if (kind == item) null else item },
                        label = s(item.title),
                    )
                }
            }
        }

        if (shown.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(48.dp), tint = extended.textSecondary)
                    Text(
                        if (live.isEmpty()) "Tu bóveda está vacía" else "Sin coincidencias",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        color = extended.textPrimary,
                    )
                    Text(
                        if (live.isEmpty()) "Pulsa + para guardar tu primer acceso o nota." else "Prueba otra búsqueda o cambia los filtros.",
                        style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary,
                    )
                }
            }
        }
        items(shown, key = { it.id }) { entry ->
            KryptoCard(onClick = { onOpen(entry) }) {
                // While searching, the original shows the item's folder path.
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    EntryBadge(entry.badgeKind, appearance = entry.badgeAppearance(iconImages), title = entry.title)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(entry.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = extended.textPrimary, maxLines = 1)
                        Text(
                            if (term.isNotEmpty()) entry.folder.joinToString(" / ").ifEmpty { "Raíz" } else entry.subtitle,
                            fontSize = 12.sp, color = extended.textSecondary, maxLines = 1)
                    }
                    if (entry.hasConflict) Icon(Icons.Outlined.Warning, "Conflicto", tint = Color(0xFFF59E0B), modifier = Modifier.size(20.dp))
                    if (entry.favorite) Icon(Icons.Outlined.Star, "Favorito", tint = extended.accent, modifier = Modifier.size(24.dp))
                }
            }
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
                Text(entry.subtitle, color = extended.textSecondary)
            }
            IconButton(
                onClick = { onSave(entry.withFavorite(!entry.favorite)) },
                enabled = !busy && entry.isEditable,
            ) {
                Icon(
                    if (entry.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (entry.favorite) "Quitar de favoritos" else "Añadir a favoritos",
                    tint = extended.accent,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Desktop owns folders and recipients; the phone's own key is the only access.
            KryptoAssistChip(
                text = entry.folder.joinToString(" / ").ifEmpty { s(R.string.no_folder) },
                icon = Icons.Outlined.Folder,
                onClick = {},
            )
            KryptoAssistChip(
                text = quantityStringResource(R.plurals.access_count, 1, 1),
                icon = Icons.Outlined.Key,
                onClick = {},
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            entry.hasConflict -> InfoCard("Este elemento se editó a la vez en dos dispositivos. Se conservan ambas versiones; resuélvelo en Desktop.", warning = true)
            !entry.contentSupported -> InfoCard("Este elemento tiene campos que Android aún no puede mostrar ni editar. Se conserva intacto y puedes abrirlo en Desktop.")
        }
        if (entry.kind == LocalEntryKind.LOGIN) {
            SecretValueCard("Usuario", entry.username)
            SecretValueCard("Contraseña", entry.password, secret = true)
            entry.urls.forEach { SecretValueCard("Sitio web", it) }
            (entry.content as? org.kryptopass.android.vault.EntryContent.Login)?.totp?.displayRows()?.forEach {
                SecretValueCard(it.label, it.value, it.secret, it.multiline)
            }
        } else if (entry.kind == LocalEntryKind.NOTE) {
            KryptoCard { MarkdownPreview(entry.value) }
        } else {
            entry.content?.displayRows()?.forEach { SecretValueCard(it.label, it.value, it.secret, it.multiline) }
        }
        if (entry.notes.isNotBlank()) SecretValueCard("Notas", entry.notes, multiline = true)
        // The editor covers login and note only; the other kinds are shown in full but not edited yet.
        PrimaryButton(s(R.string.edit_entry), Icons.Outlined.Edit,
            enabled = !busy && canEdit && entry.isEditable && (entry.kind == LocalEntryKind.LOGIN || entry.kind == LocalEntryKind.NOTE), onClick = onEdit)
        if (entry.trashed) {
            PrimaryButton(s(R.string.restore_entry), Icons.Outlined.RestoreFromTrash, enabled = !busy && entry.isEditable) {
                onSave(entry.withTrash(false))
            }
        } else TextButton(
            onClick = { confirmTrash = true },
            enabled = !busy && entry.isEditable,
            modifier = Modifier.fillMaxWidth().height(44.dp),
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

/** Value row with a real sensitive copy that clears after the user's cleanup delay. */
@Composable
private fun SecretValueCard(label: String, value: String, secret: Boolean = false, multiline: Boolean = false) {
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
            if (secret) IconButton(onClick = { visible = !visible }, modifier = Modifier.size(44.dp)) {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (visible) "Ocultar $label" else "Mostrar $label",
                    tint = extended.textPrimary,
                )
            }
            if (value.isNotEmpty()) IconButton(
                onClick = {
                    SensitiveClipboard.copy(context, value, ClipboardCleanupPreferences.getSeconds(context))
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "Copiar $label", tint = extended.textPrimary)
            }
        }
    }
}
