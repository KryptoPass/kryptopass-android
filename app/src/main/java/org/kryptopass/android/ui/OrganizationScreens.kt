@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.unit.dp
import org.kryptopass.android.R

@Composable
fun OrganizationScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val editor = route.editorKey?.let { state.drafts[it] }
    val entry = state.entries.find { it.id == route.reference }
    var deleteFolder by remember { mutableStateOf<PreviewFolder?>(null) }
    PageBody {
        when (route.page) {
            Page.FOLDERS -> {
                Text(s(R.string.folder_subtitle), style = MaterialTheme.typography.bodyMedium)
                PrimaryButton(s(R.string.new_folder), Icons.Outlined.CreateNewFolder) { actions.open(UiRoute(Page.FOLDER_EDITOR, "new")) }
                state.folders.toList().forEach { folder ->
                    OutlinedCard {
                        Column(Modifier.padding(start = if (folder.parent.isEmpty()) 16.dp else 32.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Folder, null, tint = Color(folder.color), modifier = Modifier.size(32.dp))
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(folder.name, style = MaterialTheme.typography.titleMedium)
                                    Text(quantityStringResource(R.plurals.entry_count, state.entries.count { it.folder == folder.id }, state.entries.count { it.folder == folder.id }), style = MaterialTheme.typography.bodySmall)
                                }
                                HintIconButton(s(R.string.edit_folder), Icons.Outlined.Edit) { actions.open(UiRoute(Page.FOLDER_EDITOR, folder.id)) }
                            }
                            Row {
                                HintIconButton(s(R.string.move_up), Icons.Outlined.ArrowUpward) { val index = state.folders.indexOf(folder); if (index > 0) { state.folders.removeAt(index); state.folders.add(index - 1, folder) } }
                                HintIconButton(s(R.string.move_down), Icons.Outlined.ArrowDownward) { val index = state.folders.indexOf(folder); if (index < state.folders.lastIndex) { state.folders.removeAt(index); state.folders.add(index + 1, folder) } }
                                HintIconButton(s(R.string.move_folder), Icons.AutoMirrored.Outlined.DriveFileMove) { actions.open(UiRoute(Page.MOVE_FOLDER, folder.id)) }
                                HintIconButton(s(R.string.delete_folder), Icons.Outlined.DeleteOutline) { deleteFolder = folder }
                                TextButton(onClick = { actions.open(UiRoute(Page.FOLDER_EDITOR, "new", folder.id)) }) { Text(s(R.string.new_subfolder)) }
                            }
                        }
                    }
                }
            }
            Page.FOLDER_EDITOR -> {
                val folder = state.folders.find { it.id == route.reference }
                val title = state.folderDrafts[route.reference] ?: folder?.name.orEmpty()
                FormField(PreviewField(R.string.folder_name), title, { state.folderDrafts[route.reference] = it; state.dirty = true })
                ActionRow(s(R.string.appearance), Icons.Outlined.Palette, s(R.string.icon_and_color)) { actions.open(UiRoute(Page.APPEARANCE, route.reference)) }
                ActionRow(s(R.string.parent_folder), Icons.Outlined.FolderOpen, state.folders.find { it.id == state.selectedFolder }?.name ?: s(R.string.root_folder)) { actions.open(UiRoute(Page.MOVE_FOLDER, route.reference, "editor")) }
                ActionRow(s(R.string.default_recipients), Icons.Outlined.Key) { actions.open(UiRoute(Page.RECIPIENTS, reference = "", context = "folder")) }
                PrimaryButton(s(R.string.save_preview), Icons.Outlined.Check, title.isNotBlank()) {
                    if (folder == null) state.folders.add(PreviewFolder("folder-${state.nextEntryId++}", title, state.selectedFolder, state.selectedColor))
                    else state.folders[state.folders.indexOf(folder)] = folder.copy(name = title, parent = state.selectedFolder, color = state.selectedColor)
                    state.dirty = false; actions.back()
                }
            }
            Page.RECIPIENTS -> {
                val selected = remember { mutableStateListOf<String>().apply {
                    addAll(editor?.recipients ?: entry?.presentation?.recipients ?: if (entry != null) listOf("ana") else state.selectedKeys)
                } }
                InfoCard(s(R.string.recipients_hint))
                previewKeys.forEach { key ->
                    Row(Modifier.fillMaxWidth().toggleable(key.id in selected, role = Role.Checkbox) {
                        if (it) selected.add(key.id) else selected.remove(key.id)
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(key.id in selected, onCheckedChange = null)
                        Column(Modifier.weight(1f)) { Text(key.name, style = MaterialTheme.typography.titleMedium); Text(key.email, style = MaterialTheme.typography.bodySmall) }
                        if (key.privateKey) Text(s(R.string.your_key), style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (selected.isEmpty()) Text(s(R.string.select_key_hint), color = MaterialTheme.colorScheme.error)
                PrimaryButton(s(R.string.use_selection), enabled = selected.isNotEmpty()) {
                    if (editor != null) { editor.recipients.clear(); editor.recipients.addAll(selected) }
                    else if (entry != null) {
                        state.entries[state.entries.indexOf(entry)] = entry.copy(presentation = (entry.presentation ?: initialPresentation(entry.kind, true)).copy(recipients = selected.toList()))
                    } else { state.selectedKeys.clear(); state.selectedKeys.addAll(selected) }
                    actions.back()
                }
            }
            Page.APPEARANCE -> {
                val picker = state.appearancePicks.getOrPut(route.token) {
                    AppearancePickerUi(editor?.appearance ?: EntryAppearance(state.selectedAppearance, state.selectedColor))
                }
                SectionTitle(s(R.string.icon))
                val icons = listOf(Triple("shield", Icons.Outlined.Shield, R.string.icon_shield),
                    Triple("folder", Icons.Outlined.Folder, R.string.folder), Triple("work", Icons.Outlined.WorkOutline, R.string.icon_work),
                    Triple("home", Icons.Outlined.Home, R.string.icon_home), Triple("star", Icons.Outlined.StarOutline, R.string.icon_star),
                    Triple("key", Icons.Outlined.Key, R.string.icon_key))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    icons.forEach { (id, icon, label) ->
                        val hint = s(R.string.icon_option, s(label))
                        IconHint(hint) {
                            FilledIconToggleButton(picker.appearance.icon == id, { picker.appearance = picker.appearance.copy(icon = id, image = "") }, modifier = Modifier.size(56.dp)) {
                                Icon(icon, hint)
                            }
                        }
                    }
                }
                SectionTitle(s(R.string.color))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(0xff3daee9L, 0xff27ae60L, 0xff9b59b6L, 0xfff67400L, 0xffda4453L, 0xff7f8c8dL).forEachIndexed { index, color ->
                        val hint = s(R.string.color_option, index + 1)
                        IconHint(hint) {
                            FilledIconToggleButton(checked = picker.appearance.color == color, onCheckedChange = { picker.appearance = picker.appearance.copy(color = color) },
                                modifier = Modifier.size(48.dp), colors = IconButtonDefaults.filledIconToggleButtonColors(
                                    containerColor = Color(color), contentColor = Color.White,
                                    checkedContainerColor = Color(color), checkedContentColor = Color.White)) {
                                Icon(if (picker.appearance.color == color) Icons.Outlined.Check else Icons.Outlined.Circle, hint)
                            }
                        }
                    }
                }
                TextButton(onClick = { picker.appearance = picker.appearance.copy(color = null) }) { Text(s(R.string.no_color)) }
                SectionTitle(s(R.string.image))
                ActionRow(s(R.string.choose_image), Icons.Outlined.Image, picker.appearance.image.ifEmpty { s(R.string.image_hint) }) { actions.open(UiRoute(Page.FILE_PICKER, context = "image", editorKey = route.editorKey, selectionKey = route.token)) }
                ActionRow(s(R.string.automatic_favicon), Icons.Outlined.Language, s(R.string.favicon_demo_hint), onClick = actions.preview)
                if (picker.appearance.image.isNotEmpty()) TextButton(onClick = { picker.appearance = picker.appearance.copy(image = "") }) { Text(s(R.string.remove_image)) }
                PrimaryButton(s(R.string.use_selection)) {
                    if (editor != null) editor.appearance = picker.appearance
                    else { state.selectedAppearance = picker.appearance.icon; state.selectedColor = picker.appearance.color ?: 0xff7f8c8dL }
                    actions.back()
                }
            }
            else -> {
                var query by remember { mutableStateOf("") }
                var selected by remember { mutableStateOf(editor?.folder ?: if (route.page == Page.MOVE_ENTRY) entry?.folder.orEmpty()
                    else state.folders.find { it.id == route.reference }?.parent ?: state.selectedFolder) }
                SearchField(query) { query = it }
                if (route.context == "related") {
                    state.entries.filter { it.id != route.reference && !it.trashed && it.title.contains(query, true) }.forEach { entry ->
                        ActionRow(entry.title, entry.kind.icon, s(entry.kind.title)) {
                            if (editor != null) editor.relatedEntry = entry.id
                            else {
                                val source = state.entries.find { it.id == route.reference }
                                if (source != null) state.entries[state.entries.indexOf(source)] = source.copy(presentation = (source.presentation ?: initialPresentation(source.kind, true)).copy(relatedEntry = entry.id))
                            }
                            actions.back()
                        }
                    }
                    TextButton(onClick = {
                        if (editor != null) editor.relatedEntry = ""
                        else if (entry != null) state.entries[state.entries.indexOf(entry)] = entry.copy(presentation = (entry.presentation ?: initialPresentation(entry.kind, true)).copy(relatedEntry = ""))
                        actions.back()
                    }) { Text(s(R.string.remove_link)) }
                    ActionRow(s(R.string.create_related), Icons.Outlined.Add) { actions.open(UiRoute(Page.TYPE_PICKER, route.reference, "related-create", editorKey = route.editorKey)) }
                } else {
                    ChoiceRow(s(R.string.root_folder), selected.isEmpty()) { selected = "" }
                    state.folders.filter { (route.page != Page.MOVE_FOLDER || it.id != route.reference) && it.name.contains(query, true) }.forEach { folder ->
                        ChoiceRow(folder.name, selected == folder.id, state.folders.find { it.id == folder.parent }?.name) { selected = folder.id }
                    }
                    PrimaryButton(s(R.string.use_selection)) {
                        if (editor != null) editor.folder = selected
                        else if (route.context == "editor") state.selectedFolder = selected
                        else {
                            if (route.page == Page.MOVE_ENTRY) {
                                val index = state.entries.indexOfFirst { it.id == route.reference }
                                if (index >= 0) state.entries[index] = state.entries[index].copy(folder = selected)
                            } else {
                                val index = state.folders.indexOfFirst { it.id == route.reference }
                                if (index >= 0) state.folders[index] = state.folders[index].copy(parent = selected)
                            }
                        }
                        actions.back()
                    }
                }
            }
        }
    }
    deleteFolder?.let { folder -> ConfirmDialog(s(R.string.delete_folder), s(R.string.delete_folder_notice), s(R.string.delete), onDismiss = { deleteFolder = null }, onConfirm = {
        state.folders.remove(folder)
        state.entries.indices.forEach { index -> if (state.entries[index].folder == folder.id) state.entries[index] = state.entries[index].copy(folder = "") }
        state.folders.indices.forEach { index -> if (state.folders[index].parent == folder.id) state.folders[index] = state.folders[index].copy(parent = "") }
        deleteFolder = null
    }) }
}
