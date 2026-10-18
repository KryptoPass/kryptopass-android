@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R

@Composable
fun VaultScreen(state: PreviewUiState, actions: UiActions, route: UiRoute = UiRoute(Page.VAULT)) {
    val extended = LocalKryptoColors.current
    var search by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf<EntryKind?>(null) }
    var mode by remember { mutableStateOf(if (route.reference.isNotEmpty() && route.reference != "mail") "browse" else "all") }
    val reference = if (mode == "browse") route.reference.takeIf { it != "mail" && it != "new" }.orEmpty() else ""
    val searching = search.trim().isNotEmpty()

    fun getFolderPath(folderId: String): String {
        val names = mutableListOf<String>()
        var current = state.folders.find { it.id == folderId }
        val visited = mutableSetOf<String>()
        while (current != null && current.id !in visited) {
            names.add(0, current.name)
            visited.add(current.id)
            current = state.folders.find { it.id == current.parent }
        }
        return if (names.isEmpty()) "Raíz" else names.joinToString(" / ")
    }

    val shownFolders = if (mode == "browse" && !searching) {
        state.folders.filter { it.parent == reference }
    } else {
        emptyList()
    }

    val matching = state.entries.filter { e ->
        val inScope = when (mode) {
            "trash" -> e.trashed
            "favorites" -> e.favorite && !e.trashed
            else -> !e.trashed
        }
        val location = searching || mode != "browse" || e.folder == reference
        val kindMatch = kind == null || e.kind == kind
        val term = search.trim().lowercase()
        val termMatch = term.isEmpty() || (e.title + " " + s(e.kind.title) + " " + getFolderPath(e.folder)).lowercase().contains(term)
        inScope && location && kindMatch && termMatch
    }
    val shown = if (sort) matching.sortedBy { it.title } else matching

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                if (reference.isNotEmpty()) getFolderPath(reference) else "Todo lo importante, a mano",
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
                color = extended.textPrimary,
            )
        }
        item {
            Text(
                "Organiza tus accesos, notas y documentos.",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = extended.textSecondary,
            )
        }
        item {
            Spacer(Modifier.height(4.dp))
            SearchField(search, placeholder = "Buscar") { search = it }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KryptoFilterChip(
                    selected = mode == "all",
                    onClick = { mode = "all" },
                    label = "Todos",
                )
                KryptoFilterChip(
                    selected = mode == "favorites",
                    onClick = { mode = "favorites" },
                    label = "Favoritos",
                    icon = Icons.Outlined.StarOutline,
                )
                KryptoFilterChip(
                    selected = mode == "trash",
                    onClick = { mode = "trash" },
                    label = "Papelera",
                    icon = Icons.Outlined.DeleteOutline,
                )
                KryptoFilterChip(
                    selected = mode == "browse",
                    onClick = { mode = "browse" },
                    label = "Carpetas",
                    icon = Icons.Outlined.Folder,
                )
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
                TextButton(onClick = { sort = !sort }) {
                    Icon(Icons.AutoMirrored.Outlined.Sort, null, Modifier.size(18.dp), tint = extended.accent)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (sort) "Nombre" else "Recientes",
                        fontSize = 14.sp,
                        color = extended.accent,
                    )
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
        if (shown.isEmpty() && shownFolders.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(48.dp), tint = extended.textSecondary)
                    Text("Sin coincidencias", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = extended.textPrimary)
                    Text("Prueba otra búsqueda o cambia los filtros.", style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary)
                }
            }
        }
        items(shownFolders, key = { "folder-${it.id}" }) { folder ->
            KryptoCard(onClick = { actions.open(UiRoute(Page.VAULT, reference = folder.id)) }) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    KindBadge(null, isFolder = true, appearance = EntryAppearance(color = folder.color))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            folder.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                        Text(
                            getFolderPath(folder.id),
                            fontSize = 12.sp,
                            color = extended.textSecondary,
                        )
                    }
                }
            }
        }
        items(shown, key = { it.id }) { entry ->
            val subtitle = when {
                searching -> getFolderPath(entry.folder)
                entry.kind == EntryKind.LOGIN -> {
                    (entry.presentation?.fields ?: previewFields(entry.kind)).firstOrNull { it.label == R.string.username }?.value ?: "ana@example.test"
                }
                else -> s(entry.kind.title)
            }
            KryptoCard(onClick = { actions.open(UiRoute(Page.ENTRY_DETAIL, entry.id)) }) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    KindBadge(entry.kind, appearance = entry.presentation?.appearance ?: EntryAppearance(), title = entry.title)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            entry.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            subtitle,
                            fontSize = 12.sp,
                            color = extended.textSecondary,
                            maxLines = 1,
                        )
                    }
                    if (entry.favorite) {
                        Icon(
                            Icons.Outlined.Star,
                            contentDescription = s(R.string.favorite),
                            tint = extended.accent,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TypePickerScreen(route: UiRoute, actions: UiActions) {
    val extended = LocalKryptoColors.current
    PageBody {
        Text(s(R.string.choose_entry_type), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = extended.textPrimary)
        Text(s(R.string.choose_entry_hint), color = extended.textSecondary)
        EntryKind.entries.forEach { kind ->
            KryptoCard(onClick = { actions.open(UiRoute(Page.ENTRY_EDITOR, "new", kind.name, linkToEditorKey = route.editorKey, linkToEntryId = route.reference.takeIf { route.context == "related-create" && route.editorKey == null })) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    KindIconBox(kind)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s(kind.title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = extended.textPrimary)
                        Text(kind.description, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
                    }
                    Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = extended.textSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
fun EntryDetailScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val extended = LocalKryptoColors.current
    val entry = state.entries.find { it.id == route.reference } ?: state.entries.first()
    val presentation = entry.presentation ?: initialPresentation(entry.kind, true)
    val fields = presentation.fields
    val related = state.entries.find { it.id == presentation.relatedEntry && !it.trashed }
    var deleting by remember { mutableStateOf(false) }
    PageBody {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            KindBadge(entry.kind, Modifier.size(56.dp), presentation.appearance, title = entry.title)
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = extended.textPrimary)
                Text(s(entry.kind.title), color = extended.textSecondary)
            }
            HintIconToggleButton(s(R.string.toggle_favorite),
                if (entry.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, entry.favorite) {
                val index = state.entries.indexOf(entry); state.entries[index] = entry.copy(favorite = !entry.favorite)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KryptoAssistChip(
                text = state.folders.find { it.id == entry.folder }?.name ?: s(R.string.no_folder),
                icon = Icons.Outlined.Folder,
                onClick = { actions.open(UiRoute(Page.MOVE_ENTRY, entry.id)) },
            )
            KryptoAssistChip(
                text = quantityStringResource(R.plurals.access_count, presentation.recipients.size, presentation.recipients.size),
                icon = Icons.Outlined.Key,
                onClick = { actions.open(UiRoute(Page.RECIPIENTS, entry.id)) },
            )
        }
        if (route.page == Page.VERSION_DETAIL) InfoCard(s(R.string.historical_version_notice))
        if (entry.kind in listOf(EntryKind.TOTP, EntryKind.LOGIN)) {
            TotpDisplayCard(
                code = "123  456",
                progress = 0.65f,
                actions = actions,
                onQrClick = { actions.open(UiRoute(Page.QR, entry.id)) },
                onCopySeedClick = actions.preview,
            )
        }
        if (entry.kind == EntryKind.NOTE) {
            KryptoCard {
                MarkdownPreview(fields.first().value)
            }
            ValueCard(fields.last(), actions)
        } else if (entry.kind == EntryKind.CUSTOM) {
            fields.chunked(2).forEach { pair ->
                if (pair.size == 2) ValueCard(pair[1].copy(customLabel = pair[0].value.ifBlank { s(R.string.field_value) }, secret = presentation.customHidden), actions)
            }
        } else fields.filter { entry.kind != EntryKind.LOGIN || it.label != R.string.totp_seed }.forEach { ValueCard(it, actions) }
        presentation.extraFields.forEach { row ->
            if (entry.kind == EntryKind.CUSTOM) ValueCard(PreviewField(R.string.field_value, row.values.getOrElse(1) { "" },
                secret = presentation.customHidden, customLabel = row.values.firstOrNull()?.ifBlank { s(R.string.field_value) }), actions)
            else {
                SectionTitle(s(R.string.additional_fields))
                listOf(R.string.document_type, R.string.document_number, R.string.country, R.string.expiry_date).forEachIndexed { index, label ->
                    ValueCard(PreviewField(label, row.values.getOrElse(index) { "" }), actions)
                }
            }
        }
        if (presentation.notes.isNotEmpty()) ValueCard(PreviewField(R.string.notes, presentation.notes, multiline = true), actions)
        if (entry.kind == EntryKind.WIFI) ListItem(headlineContent = { Text(s(R.string.hidden_network)) }, supportingContent = { Text(s(if (presentation.hiddenNetwork) R.string.yes else R.string.no)) })
        if (presentation.sourceFile.isNotEmpty()) ValueCard(PreviewField(R.string.example_file, presentation.sourceFile), actions)
        if (presentation.appearance.image.isNotEmpty()) ValueCard(PreviewField(R.string.example_image, presentation.appearance.image), actions)
        if (entry.kind in listOf(EntryKind.WIFI, EntryKind.TOTP, EntryKind.LOGIN)) ActionRow(s(R.string.show_qr), Icons.Outlined.QrCode2) { actions.open(UiRoute(Page.QR, entry.id)) }
        SectionTitle(s(R.string.organization))
        if (related != null) ActionRow(related.title, related.kind.icon, s(R.string.related_entry)) { actions.open(UiRoute(Page.ENTRY_DETAIL, related.id)) }
        ActionRow(s(R.string.change_relation), Icons.Outlined.Link, if (related == null) s(R.string.no_related_entry) else s(R.string.related_entry_hint)) { actions.open(UiRoute(Page.MOVE_ENTRY, entry.id, "related")) }
        if (entry.kind == EntryKind.LOGIN) {
            ActionRow(s(R.string.history), Icons.Outlined.History, s(R.string.history_subtitle)) { actions.open(UiRoute(Page.HISTORY, entry.id)) }
            ActionRow(s(R.string.activity), Icons.Outlined.Timeline) { actions.open(UiRoute(Page.ACTIVITY, entry.id)) }
        }
        if (route.page != Page.VERSION_DETAIL) PrimaryButton(s(R.string.edit_entry), Icons.Outlined.Edit) { actions.open(UiRoute(Page.ENTRY_EDITOR, entry.id, entry.kind.name)) }
        if (entry.trashed) {
            PrimaryButton(s(R.string.restore_entry), Icons.Outlined.RestoreFromTrash) {
                val index = state.entries.indexOf(entry); state.entries[index] = entry.copy(trashed = false); actions.back()
            }
        }
        TextButton(
            onClick = { deleting = true },
            modifier = Modifier.fillMaxWidth().height(44.dp),
        ) {
            Text(
                text = s(if (entry.trashed) R.string.delete_permanently else R.string.move_to_trash),
                color = Color(0xFFEF4444),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    if (deleting) ConfirmDialog(s(if (entry.trashed) R.string.delete_permanently else R.string.move_to_trash), s(R.string.preview_delete_notice), s(R.string.confirm),
        onDismiss = { deleting = false }, onConfirm = {
            deleting = false
            if (entry.trashed) state.entries.remove(entry) else state.entries[state.entries.indexOf(entry)] = entry.copy(trashed = true)
            actions.back()
        })
}

@Composable
fun EntryExtrasScreen(route: UiRoute, actions: UiActions) {
    PageBody {
        when (route.page) {
            Page.HISTORY -> {
                InfoCard(s(R.string.history_notice))
                listOf("16 oct 2026 · 09:30", "12 oct 2026 · 15:42", "1 oct 2026 · 11:08").forEachIndexed { index, date ->
                    ActionRow(s(if (index == 0) R.string.current_version else R.string.previous_version), Icons.Outlined.History, date) {
                        actions.open(UiRoute(Page.VERSION_DETAIL, route.reference))
                    }
                }
            }
            Page.ACTIVITY -> {
                listOf(R.string.event_updated, R.string.event_password_changed, R.string.event_created).forEach { label ->
                    ListItem(headlineContent = { Text(s(label)) }, supportingContent = { Text("16 oct 2026 · 09:30") }, leadingContent = { Icon(Icons.Outlined.CheckCircleOutline, null) })
                }
                PrimaryButton(s(R.string.export_activity), Icons.Outlined.FileDownload, onClick = actions.preview)
            }
            else -> {
                InfoCard(s(R.string.qr_demo_notice))
                val ink = MaterialTheme.colorScheme.onSurface
                val paper = MaterialTheme.colorScheme.surface
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(240.dp).padding(20.dp)) {
                        drawRect(paper)
                        val grid = listOf("11111110010111111", "10000010101100001", "10111010010101101", "10111010110101101", "10111010001101101", "10000010110100001", "11111110101111111", "00000000011000000", "10110111010110101", "01001000111010010", "11011011100101110", "00000000110000010", "11111110101111001", "10000010111001010", "10111010001110101", "10000010110000110", "11111110101110101")
                        val cell = size.width / 21f
                        grid.forEachIndexed { y, row -> row.forEachIndexed { x, bit -> if (bit == '1') drawRect(ink, Offset((x + 2) * cell, (y + 2) * cell), Size(cell, cell)) } }
                    }
                }
                Text(s(R.string.qr_not_scannable), style = MaterialTheme.typography.bodySmall)
                PrimaryButton(s(R.string.close), onClick = actions.back)
            }
        }
    }
}
