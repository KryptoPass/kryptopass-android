@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R

@Composable
fun OrganizationScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val editor = route.editorKey?.let { state.drafts[it] }
    val entry = state.entries.find { it.id == route.reference }
    var deleteFolder by remember { mutableStateOf<PreviewFolder?>(null) }

    PageBody {
        when (route.page) {
            Page.FOLDERS -> {
                Button(
                    onClick = { actions.open(UiRoute(Page.FOLDER_EDITOR, "new")) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.accent,
                        contentColor = Color.White,
                    ),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            s(R.string.new_folder),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                state.folders.toList().forEach { folder ->
                    val folderColor = Color(folder.color.toInt())
                    val count = state.entries.count { it.folder == folder.id && !it.trashed }
                    val subfolders = state.folders.filter { it.parent == folder.id }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = extended.cardBackground,
                        border = BorderStroke(1.dp, if (isDark) extended.cardBorder else Color(0xFFE2E8F0)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val avatarBg = if (isDark) folderColor.copy(alpha = 0.25f) else folderColor.copy(alpha = 0.16f)
                            val avatarBorder = if (isDark) folderColor.copy(alpha = 0.55f) else folderColor.copy(alpha = 0.40f)
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .background(avatarBg, RoundedCornerShape(13.dp))
                                    .border(BorderStroke(1.5.dp, avatarBorder), RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = folderColor,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    folder.name,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = extended.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isDark) folderColor.copy(alpha = 0.20f) else folderColor.copy(alpha = 0.12f),
                                        border = BorderStroke(0.5.dp, folderColor.copy(alpha = 0.35f)),
                                    ) {
                                        Text(
                                            text = "$count ${if (count == 1) "elem." else "elems."}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = folderColor,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                    if (subfolders.isNotEmpty()) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F0F7),
                                        ) {
                                            Text(
                                                text = "+${subfolders.size} sub.",
                                                fontSize = 11.sp,
                                                color = extended.textSecondary,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    val parentName = state.folders.find { it.id == folder.parent }?.name
                                    val locationText = if (parentName != null) "$parentName › ${folder.name}" else "En carpeta raíz"
                                    Text(
                                        locationText,
                                        fontSize = 12.sp,
                                        color = extended.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { actions.open(UiRoute(Page.FOLDER_EDITOR, folder.id)) },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.Edit,
                                    contentDescription = s(R.string.edit_folder),
                                    tint = extended.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { deleteFolder = folder },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = s(R.string.delete_folder),
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }

            Page.FOLDER_EDITOR -> {
                val folder = state.folders.find { it.id == route.reference }
                val title = state.folderDrafts[route.reference] ?: folder?.name.orEmpty()
                FormField(
                    PreviewField(R.string.folder_name),
                    title,
                    { state.folderDrafts[route.reference] = it; state.dirty = true },
                )
                ActionRow(
                    s(R.string.parent_folder),
                    Icons.Outlined.FolderOpen,
                    state.folders.find { it.id == state.selectedFolder }?.name ?: s(R.string.root_folder),
                ) {
                    actions.open(UiRoute(Page.MOVE_FOLDER, route.reference, "editor"))
                }
                ActionRow(
                    s(R.string.appearance),
                    Icons.Outlined.Palette,
                    s(R.string.icon_and_color),
                ) {
                    actions.open(UiRoute(Page.APPEARANCE, route.reference))
                }
                ActionRow(
                    s(R.string.default_recipients),
                    Icons.Outlined.Key,
                    "Destinatarios OpenPGP",
                ) {
                    actions.open(UiRoute(Page.RECIPIENTS, reference = "", context = "folder"))
                }
                PrimaryButton(s(R.string.save_preview), Icons.Outlined.Check, title.isNotBlank()) {
                    if (folder == null) {
                        state.folders.add(
                            PreviewFolder("folder-${state.nextEntryId++}", title, state.selectedFolder, state.selectedColor)
                        )
                    } else {
                        val index = state.folders.indexOf(folder)
                        state.folders[index] = folder.copy(
                            name = title,
                            parent = state.selectedFolder,
                            color = state.selectedColor,
                        )
                    }
                    state.dirty = false
                    actions.back()
                }
            }

            Page.RECIPIENTS -> {
                val selected = remember {
                    mutableStateListOf<String>().apply {
                        addAll(
                            editor?.recipients
                                ?: entry?.presentation?.recipients
                                ?: if (entry != null) listOf("ana") else state.selectedKeys
                        )
                    }
                }

                // Info banner matching OrganizationPage.qml lines 501-539
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isDark) Color(0xFF202024) else Color(0xFFF0EFF6),
                    border = if (isDark) null else BorderStroke(1.dp, Color(0xFFE2E1E9)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .background(extended.accent.copy(alpha = 0.15f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Key,
                                contentDescription = null,
                                tint = extended.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            text = "Elige qué claves OpenPGP podrán descifrar este elemento.",
                            fontSize = 13.sp,
                            color = extended.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Key cards matching OrganizationPage.qml lines 542-668
                previewKeys.forEach { key ->
                    val isSelected = key.id in selected
                    val cardBg = if (isSelected) (if (isDark) Color(0xFF1E293B) else Color(0xFFEEF3FF)) else extended.cardBackground
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (isSelected) selected.remove(key.id) else selected.add(key.id)
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = cardBg,
                        border = BorderStroke(
                            if (isSelected) 2.dp else 1.dp,
                            if (isSelected) extended.accent else extended.cardBorder,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Custom checkbox matching QML
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .background(
                                        if (isSelected) extended.accent else Color.Transparent,
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isSelected) extended.accent else Color.Transparent,
                                    border = BorderStroke(
                                        2.dp,
                                        if (isSelected) extended.accent else extended.textSecondary,
                                    ),
                                ) {
                                    if (isSelected) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            // Key avatar matching QML
                            val avatarBg = if (isDark) Color(0xFF2D2D32) else Color(0xFFE8E7EF)
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(avatarBg, RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Key,
                                    contentDescription = null,
                                    tint = if (isSelected) extended.accent else extended.textPrimary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }

                            // Key details
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        key.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isSelected && !isDark) Color(0xFF1D4ED8) else extended.textPrimary,
                                    )
                                    if (key.privateKey) {
                                        val badgeBg = if (isDark) Color(0xFF064E3B) else Color(0xFFD1FADF)
                                        val badgeBorder = if (isDark) Color(0xFF059669) else Color(0xFFA6F4C5)
                                        val badgeText = if (isDark) Color(0xFF34D399) else Color(0xFF027A48)
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = badgeBg,
                                            border = BorderStroke(1.dp, badgeBorder),
                                        ) {
                                            Text(
                                                text = "Tu clave",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = badgeText,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    key.email,
                                    fontSize = 13.sp,
                                    color = extended.textSecondary,
                                    maxLines = 1,
                                )
                                Text(
                                    key.fingerprint,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = extended.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                if (selected.isEmpty()) {
                    Text(
                        text = "Selecciona al menos una clave para poder cifrar el elemento.",
                        fontSize = 13.sp,
                        color = Color(0xFFEF4444),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    )
                }

                PrimaryButton(
                    label = s(R.string.use_selection),
                    icon = Icons.Outlined.Check,
                    enabled = selected.isNotEmpty(),
                ) {
                    if (editor != null) {
                        editor.recipients.clear()
                        editor.recipients.addAll(selected)
                    } else if (entry != null) {
                        val index = state.entries.indexOf(entry)
                        state.entries[index] = entry.copy(
                            presentation = (entry.presentation ?: initialPresentation(entry.kind, true)).copy(
                                recipients = selected.toList()
                            )
                        )
                    } else {
                        state.selectedKeys.clear()
                        state.selectedKeys.addAll(selected)
                    }
                    actions.back()
                }
            }

            Page.APPEARANCE -> {
                val picker = state.appearancePicks.getOrPut(route.token) {
                    AppearancePickerUi(editor?.appearance ?: EntryAppearance(state.selectedAppearance, state.selectedColor))
                }
                SectionTitle(s(R.string.icon))
                val icons = listOf(
                    Triple("shield", Icons.Outlined.Shield, R.string.icon_shield),
                    Triple("folder", Icons.Outlined.Folder, R.string.folder),
                    Triple("work", Icons.Outlined.WorkOutline, R.string.icon_work),
                    Triple("home", Icons.Outlined.Home, R.string.icon_home),
                    Triple("star", Icons.Outlined.StarOutline, R.string.icon_star),
                    Triple("key", Icons.Outlined.Key, R.string.icon_key),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    icons.forEach { (id, icon, label) ->
                        val hint = s(R.string.icon_option, s(label))
                        val isChecked = picker.appearance.icon == id
                        IconHint(hint) {
                            Surface(
                                selected = isChecked,
                                onClick = { picker.appearance = picker.appearance.copy(icon = id, image = "") },
                                shape = CircleShape,
                                color = if (isChecked) {
                                    if (isDark) Color(0xFF1E3A8A) else Color(0xFFDBEAFE)
                                } else {
                                    if (isDark) Color(0xFF26262B) else Color(0xFFF1F5F9)
                                },
                                border = BorderStroke(
                                    if (isChecked) 1.5.dp else 1.dp,
                                    if (isChecked) extended.accent else extended.cardBorder,
                                ),
                                modifier = Modifier.size(52.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        icon,
                                        contentDescription = hint,
                                        tint = if (isChecked) extended.accent else extended.textSecondary,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                SectionTitle(s(R.string.color))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    listOf(0xff3daee9L, 0xff27ae60L, 0xff9b59b6L, 0xfff67400L, 0xffda4453L, 0xff7f8c8dL).forEachIndexed { index, color ->
                        val hint = s(R.string.color_option, index + 1)
                        val isChecked = picker.appearance.color == color
                        IconHint(hint) {
                            Surface(
                                selected = isChecked,
                                onClick = { picker.appearance = picker.appearance.copy(color = color) },
                                shape = CircleShape,
                                color = Color(color),
                                border = if (isChecked) {
                                    BorderStroke(2.5.dp, extended.textPrimary)
                                } else {
                                    BorderStroke(1.dp, Color(color).copy(alpha = 0.5f))
                                },
                                modifier = Modifier.size(46.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (isChecked) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = hint,
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = { picker.appearance = picker.appearance.copy(color = null) }) {
                    Text(s(R.string.no_color), color = extended.accent)
                }
                SectionTitle(s(R.string.image))
                ActionRow(
                    s(R.string.choose_image),
                    Icons.Outlined.Image,
                    picker.appearance.image.ifEmpty { s(R.string.image_hint) },
                ) {
                    actions.open(UiRoute(Page.FILE_PICKER, context = "image", editorKey = route.editorKey, selectionKey = route.token))
                }
                ActionRow(
                    s(R.string.automatic_favicon),
                    Icons.Outlined.Language,
                    s(R.string.favicon_demo_hint),
                    onClick = actions.preview,
                )
                if (picker.appearance.image.isNotEmpty()) {
                    TextButton(onClick = { picker.appearance = picker.appearance.copy(image = "") }) {
                        Text(s(R.string.remove_image), color = Color(0xFFEF4444))
                    }
                }
                PrimaryButton(s(R.string.use_selection)) {
                    if (editor != null) editor.appearance = picker.appearance
                    else {
                        state.selectedAppearance = picker.appearance.icon
                        state.selectedColor = picker.appearance.color ?: 0xff7f8c8dL
                    }
                    actions.back()
                }
            }

            else -> {
                // MOVE_ENTRY / MOVE_FOLDER / Related Entry Picker
                val isDark = extended.isDark
                var query by remember { mutableStateOf("") }
                var selected by remember {
                    mutableStateOf(
                        editor?.folder
                            ?: if (route.page == Page.MOVE_ENTRY) entry?.folder.orEmpty()
                            else state.folders.find { it.id == route.reference }?.parent ?: state.selectedFolder
                    )
                }

                // Styled search box matching OrganizationPage.qml lines 144-197
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = extended.cardBackground,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = extended.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 14.sp,
                                color = extended.textPrimary,
                            ),
                            cursorBrush = SolidColor(extended.accent),
                            modifier = Modifier.weight(1f),
                            decorationBox = { innerTextField ->
                                if (query.isEmpty()) {
                                    Text(
                                        text = if (route.context == "related") "Buscar elemento..." else "Buscar carpeta...",
                                        fontSize = 14.sp,
                                        color = extended.textSecondary,
                                    )
                                }
                                innerTextField()
                            },
                        )
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = "Limpiar búsqueda",
                                    tint = extended.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                if (route.context == "related") {
                    // Button to remove link if one is set
                    if (selected.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                if (editor != null) editor.relatedEntry = ""
                                else if (entry != null) {
                                    val index = state.entries.indexOf(entry)
                                    state.entries[index] = entry.copy(
                                        presentation = (entry.presentation ?: initialPresentation(entry.kind, true)).copy(relatedEntry = "")
                                    )
                                }
                                actions.back()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = null, tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Quitar vínculo con elemento", color = Color(0xFFEF4444), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    // Related entries list
                    val relatedEntries = state.entries.filter {
                        it.id != route.reference && !it.trashed &&
                            (query.isEmpty() || it.title.contains(query, true) || s(it.kind.title).contains(query, true))
                    }
                    relatedEntries.forEach { e ->
                        val isSelected = selected == e.id
                        val itemBg = if (isSelected) (if (isDark) Color(0xFF1E293B) else Color(0xFFEEF3FF)) else extended.cardBackground
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected = e.id },
                            shape = RoundedCornerShape(14.dp),
                            color = itemBg,
                            border = BorderStroke(
                                if (isSelected) 2.dp else 1.dp,
                                if (isSelected) extended.accent else extended.cardBorder,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                EntryBadge(
                                    kind = e.kind,
                                    appearance = e.presentation?.appearance ?: EntryAppearance(),
                                    title = e.title,
                                    size = 40.dp,
                                    radius = 12.dp,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        e.title,
                                        fontSize = 15.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected && !isDark) Color(0xFF1D4ED8) else extended.textPrimary,
                                    )
                                    Text(
                                        s(e.kind.title),
                                        fontSize = 13.sp,
                                        color = extended.textSecondary,
                                    )
                                }
                                // Radio indicator
                                Surface(
                                    modifier = Modifier.size(22.dp),
                                    shape = CircleShape,
                                    color = Color.Transparent,
                                    border = BorderStroke(
                                        2.dp,
                                        if (isSelected) extended.accent else extended.textSecondary,
                                    ),
                                ) {
                                    if (isSelected) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Box(
                                                modifier = Modifier
                                                    .size(12.dp)
                                                    .background(extended.accent, CircleShape),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ActionRow(s(R.string.create_related), Icons.Outlined.Add) {
                        actions.open(UiRoute(Page.TYPE_PICKER, route.reference, "related-create", editorKey = route.editorKey))
                    }
                } else {
                    // Folder picker matching OrganizationPage.qml lines 199-383
                    val queryTrimmed = query.trim().lowercase()

                    // Root folder option ("Carpeta raíz")
                    val showRoot = queryTrimmed.isEmpty() ||
                        "carpeta raíz".contains(queryTrimmed) ||
                        "raíz".contains(queryTrimmed) ||
                        "raiz".contains(queryTrimmed)

                    val rootItemCount = state.entries.count { it.folder.isEmpty() && !it.trashed }
                    val rootColor = Color(0xFF3B82F6)

                    if (showRoot) {
                        val isRootSelected = selected.isEmpty()
                        val rootCardBg = if (isRootSelected) (if (isDark) rootColor.copy(alpha = 0.16f) else Color(0xFFEEF3FF)) else extended.cardBackground
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected = "" },
                            shape = RoundedCornerShape(14.dp),
                            color = rootCardBg,
                            border = BorderStroke(
                                if (isRootSelected) 2.dp else 1.dp,
                                if (isRootSelected) rootColor else if (isDark) extended.cardBorder else Color(0xFFE2E8F0),
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val rootAvatarBg = if (isDark) rootColor.copy(alpha = 0.25f) else Color(0xFFDBEAFE)
                                val rootAvatarBorder = if (isDark) rootColor.copy(alpha = 0.55f) else Color(0xFF93C5FD)
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .background(rootAvatarBg, RoundedCornerShape(13.dp))
                                        .border(BorderStroke(1.5.dp, rootAvatarBorder), RoundedCornerShape(13.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Outlined.FolderSpecial,
                                        contentDescription = null,
                                        tint = if (isDark) Color(0xFF93C5FD) else Color(0xFF2563EB),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Carpeta raíz",
                                            fontSize = 16.sp,
                                            fontWeight = if (isRootSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isRootSelected && !isDark) Color(0xFF1D4ED8) else extended.textPrimary,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isDark) rootColor.copy(alpha = 0.20f) else Color(0xFFEFF6FF),
                                            border = BorderStroke(0.5.dp, Color(0xFF3B82F6).copy(alpha = 0.4f)),
                                        ) {
                                            Text(
                                                text = "Principal",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isDark) Color(0xFF93C5FD) else Color(0xFF2563EB),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Nivel principal de la bóveda · $rootItemCount ${if (rootItemCount == 1) "elemento" else "elementos"}",
                                        fontSize = 13.sp,
                                        color = extended.textSecondary,
                                    )
                                }
                                Surface(
                                    modifier = Modifier.size(22.dp),
                                    shape = CircleShape,
                                    color = if (isRootSelected) rootColor else Color.Transparent,
                                    border = if (isRootSelected) null else BorderStroke(
                                        1.5.dp,
                                        if (isDark) Color(0xFF52525B) else Color(0xFFCBD5E1),
                                    ),
                                ) {
                                    if (isRootSelected) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Folder list
                    val folders = state.folders.filter {
                        (route.page != Page.MOVE_FOLDER || it.id != route.reference) &&
                            (queryTrimmed.isEmpty() || it.name.lowercase().contains(queryTrimmed))
                    }
                    if (folders.isEmpty() && !showRoot) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Search,
                                contentDescription = null,
                                tint = extended.textSecondary,
                                modifier = Modifier.size(40.dp),
                            )
                            Text(
                                "No se encontraron carpetas",
                                fontWeight = FontWeight.SemiBold,
                                color = extended.textPrimary,
                            )
                            Text(
                                "Prueba con otro término de búsqueda.",
                                fontSize = 13.sp,
                                color = extended.textSecondary,
                            )
                        }
                    }
                    folders.forEach { folder ->
                        val isFolderSelected = selected == folder.id
                        val folderColor = Color(folder.color.toInt())
                        val itemCount = state.entries.count { it.folder == folder.id && !it.trashed }
                        val subfolders = state.folders.filter { it.parent == folder.id }
                        val folderCardBg = if (isFolderSelected) (if (isDark) folderColor.copy(alpha = 0.16f) else folderColor.copy(alpha = 0.08f)) else extended.cardBackground
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected = folder.id },
                            shape = RoundedCornerShape(14.dp),
                            color = folderCardBg,
                            border = BorderStroke(
                                if (isFolderSelected) 2.dp else 1.dp,
                                if (isFolderSelected) folderColor else if (isDark) extended.cardBorder else Color(0xFFE2E8F0),
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val avatarBg = if (isDark) folderColor.copy(alpha = 0.25f) else folderColor.copy(alpha = 0.16f)
                                val avatarBorder = if (isDark) folderColor.copy(alpha = 0.55f) else folderColor.copy(alpha = 0.40f)
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .background(avatarBg, RoundedCornerShape(13.dp))
                                        .border(BorderStroke(1.5.dp, avatarBorder), RoundedCornerShape(13.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Outlined.Folder,
                                        contentDescription = null,
                                        tint = folderColor,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = folder.name,
                                            fontSize = 16.sp,
                                            fontWeight = if (isFolderSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isFolderSelected && !isDark) folderColor else extended.textPrimary,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isDark) folderColor.copy(alpha = 0.20f) else folderColor.copy(alpha = 0.12f),
                                            border = BorderStroke(0.5.dp, folderColor.copy(alpha = 0.35f)),
                                        ) {
                                            Text(
                                                text = "$itemCount ${if (itemCount == 1) "elem." else "elems."}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = folderColor,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        if (subfolders.isNotEmpty()) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = if (isDark) Color(0xFF26262B) else Color(0xFFF1F0F7),
                                            ) {
                                                Text(
                                                    text = "+${subfolders.size} sub.",
                                                    fontSize = 11.sp,
                                                    color = extended.textSecondary,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    val parentName = state.folders.find { it.id == folder.parent }?.name
                                    val locationText = if (parentName != null) "$parentName › ${folder.name}" else "En carpeta raíz"
                                    Text(
                                        text = locationText,
                                        fontSize = 13.sp,
                                        color = extended.textSecondary,
                                    )
                                }
                                Surface(
                                    modifier = Modifier.size(22.dp),
                                    shape = CircleShape,
                                    color = if (isFolderSelected) folderColor else Color.Transparent,
                                    border = if (isFolderSelected) null else BorderStroke(
                                        1.5.dp,
                                        if (isDark) Color(0xFF52525B) else Color(0xFFCBD5E1),
                                    ),
                                ) {
                                    if (isFolderSelected) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ActionRow(
                        title = "Nueva carpeta",
                        icon = Icons.Outlined.CreateNewFolder,
                        subtitle = "Crear una carpeta para organizar elementos",
                        onClick = { actions.open(UiRoute(Page.FOLDER_EDITOR, "new", "picker")) },
                    )
                }

                PrimaryButton(s(R.string.use_selection), Icons.Outlined.Check) {
                    if (route.context == "related") {
                        if (editor != null) editor.relatedEntry = selected
                        else {
                            val source = state.entries.find { it.id == route.reference }
                            if (source != null) {
                                val idx = state.entries.indexOf(source)
                                state.entries[idx] = source.copy(
                                    presentation = (source.presentation ?: initialPresentation(source.kind, true)).copy(relatedEntry = selected)
                                )
                            }
                        }
                    } else {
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
                    }
                    actions.back()
                }
            }
        }
    }

    deleteFolder?.let { folder ->
        ConfirmDialog(
            s(R.string.delete_folder),
            s(R.string.delete_folder_notice),
            s(R.string.delete),
            onDismiss = { deleteFolder = null },
            onConfirm = {
                state.folders.remove(folder)
                state.entries.indices.forEach { index ->
                    if (state.entries[index].folder == folder.id) state.entries[index] = state.entries[index].copy(folder = "")
                }
                state.folders.indices.forEach { index ->
                    if (state.folders[index].parent == folder.id) state.folders[index] = state.folders[index].copy(parent = "")
                }
                deleteFolder = null
            },
        )
    }
}
