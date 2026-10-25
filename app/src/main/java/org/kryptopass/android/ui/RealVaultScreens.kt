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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
                e.folder.any { it.lowercase().contains(term) } ||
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
    val hasFilters = term.isNotEmpty() || kind != null || folderFilter != null

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState.scroll,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item {
            SearchHeaderSection(
                title = "Todo lo importante, a mano",
                subtitle = "Organiza tus accesos, notas y documentos.",
                search = search,
                onSearchChange = { search = it },
                searchPlaceholder = "Buscar por título, usuario, sitio o carpeta",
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
                        onClick = { folderFilter = if (folderFilter == path) null else path },
                        label = "${path.joinToString(" / ")} (${folderCounts[path] ?: 0})",
                        icon = Icons.Outlined.Folder,
                    )
                }
            }
        }
        if (unsupportedCount > 0) {
            item {
                InfoCard(
                    if (unsupportedCount == 1) {
                        "1 elemento no se puede editar en este teléfono; se muestra en solo lectura."
                    } else {
                        "$unsupportedCount elementos no se pueden editar en este teléfono; se muestran en solo lectura."
                    },
                )
            }
        }
        error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (hasFilters) item {
            TextButton(onClick = { search = ""; kind = null; folderFilter = null }) {
                Icon(Icons.Outlined.FilterAltOff, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Limpiar búsqueda y filtros")
            }
        }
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
                    Text(if (sortByName) "Nombre A–Z" else "Orden original", fontSize = 14.sp, color = extended.accent)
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

        if (shown.isEmpty() && !busy) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        when { hasFilters -> Icons.Outlined.Search; mode == "trash" -> Icons.Outlined.DeleteOutline
                            mode == "favorites" -> Icons.Outlined.StarOutline; else -> Icons.Outlined.FolderOpen },
                        null, Modifier.size(48.dp), tint = extended.textSecondary,
                    )
                    Text(
                        when { hasFilters -> "Sin coincidencias"; mode == "trash" -> "La papelera está vacía"
                            mode == "favorites" -> "Todavía no hay favoritos"; else -> "Tu bóveda está vacía" },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        color = extended.textPrimary,
                    )
                    Text(
                        when { hasFilters -> "Prueba otra búsqueda o limpia los filtros."
                            mode == "trash" -> "Los elementos que envíes a la papelera aparecerán aquí."
                            mode == "favorites" -> "Marca la estrella de un elemento para encontrarlo aquí."
                            else -> "Pulsa + para guardar tu primer acceso o nota." },
                        style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    if (hasFilters) TextButton(onClick = { search = ""; kind = null; folderFilter = null }) {
                        Text("Limpiar filtros")
                    } else if (mode != "all") TextButton(onClick = { mode = "all" }) { Text("Ver todos") }
                }
            }
        }
        items(shown, key = { it.id }) { entry ->
            KryptoCard(onClick = { onOpen(entry) }) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    EntryBadge(entry.badgeKind, appearance = entry.badgeAppearance(iconImages), title = entry.title)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(entry.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = extended.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (entry.subtitle.isNotBlank()) {
                                Text(
                                    entry.subtitle,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    fontSize = 12.sp, color = extended.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (entry.folder.isNotEmpty()) {
                                Text(
                                    entry.folder.joinToString(" / "),
                                    modifier = Modifier.widthIn(max = 140.dp),
                                    fontSize = 12.sp, color = extended.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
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
        else if (entry.isEditable && entry.kind != LocalEntryKind.LOGIN && entry.kind != LocalEntryKind.NOTE) {
            InfoCard("Puedes consultar y copiar sus campos. La edición de este tipo de elemento se realiza en Desktop.")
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
        // The editor covers login and note only; the other kinds are shown in full but not edited yet.
        PrimaryButton(s(R.string.edit_entry), Icons.Outlined.Edit,
            enabled = !busy && canEdit && entry.isEditable && (entry.kind == LocalEntryKind.LOGIN || entry.kind == LocalEntryKind.NOTE), onClick = onEdit)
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
