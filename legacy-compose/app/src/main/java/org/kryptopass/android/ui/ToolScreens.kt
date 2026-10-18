@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.kryptopass.android.R

@Composable
fun ToolsScreen(actions: UiActions) {
    val tools = listOf(
        Triple(Page.PASSWORD_GENERATOR, Icons.Outlined.Password, R.string.generator_subtitle),
        Triple(Page.IMPORT, Icons.Outlined.FileDownload, R.string.import_subtitle),
        Triple(Page.BACKUP, Icons.Outlined.Backup, R.string.backup_subtitle),
        Triple(Page.RESTORE, Icons.Outlined.Restore, R.string.restore_subtitle),
        Triple(Page.BROWSER, Icons.Outlined.Language, R.string.browser_subtitle),
        Triple(Page.CONTACTS, Icons.Outlined.Contacts, R.string.contacts_subtitle),
        Triple(Page.ONLINE, Icons.Outlined.CloudQueue, R.string.online_subtitle),
    )
    PageBody {
        Text(s(R.string.tools_subtitle), style = MaterialTheme.typography.headlineSmall)
        tools.forEach { (page, icon, subtitle) -> ActionRow(s(page.title), icon, s(subtitle)) { actions.open(UiRoute(page)) } }
    }
}

@Composable
fun TransferScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    PageBody {
        when (route.page) {
            Page.IMPORT -> {
                InfoCard(s(R.string.import_hint))
                SectionTitle(s(R.string.export_format)); ChoiceOptions(listOf("JSON", "ZIP", "PGP"))
                ActionRow(s(R.string.choose_export), Icons.Outlined.UploadFile, state.selectedFile.ifEmpty { s(R.string.no_file_selected) }) { actions.open(UiRoute(Page.FILE_PICKER, context = "import")) }
                ActionRow(s(R.string.recipients), Icons.Outlined.Key, quantityStringResource(R.plurals.access_count, state.selectedKeys.size, state.selectedKeys.size)) { actions.open(UiRoute(Page.RECIPIENTS, reference = "")) }
                PrimaryButton(s(R.string.review_file), Icons.AutoMirrored.Outlined.FactCheck) { actions.open(UiRoute(Page.IMPORT_REVIEW)) }
            }
            Page.IMPORT_REVIEW -> {
                InfoCard(s(R.string.report_demo_notice))
                Text(s(R.string.import_summary), style = MaterialTheme.typography.headlineSmall)
                listOf(PreviewField(R.string.entries_to_import, "9"), PreviewField(R.string.folders, "4"), PreviewField(R.string.warnings, "2")).forEach { ValueCard(it, actions) }
                SectionTitle(s(R.string.included_data))
                EntryKind.entries.forEach { kind -> ListItem(headlineContent = { Text(s(kind.title)) }, leadingContent = { Icon(kind.icon, null) }, trailingContent = { Text("1") }) }
                InfoCard(s(R.string.import_omissions_hint), warning = true)
                PrimaryButton(s(R.string.import_preview), Icons.Outlined.FileDownload, onClick = actions.preview)
            }
            Page.BACKUP -> {
                InfoCard(s(R.string.backup_hint))
                InfoCard(s(R.string.backup_keys_hint), warning = true)
                SectionTitle(s(R.string.backup_destination))
                ActionRow(s(R.string.choose_destination), Icons.Outlined.FolderOpen, state.selectedFile.ifEmpty { "kryptopass-demo.kpb" }) { actions.open(UiRoute(Page.FILE_PICKER, context = "destination")) }
                SectionTitle(s(R.string.backup_access))
                ActionRow(s(R.string.recipients), Icons.Outlined.Key, quantityStringResource(R.plurals.access_count, state.selectedKeys.size, state.selectedKeys.size)) { actions.open(UiRoute(Page.RECIPIENTS, reference = "")) }
                ActionRow(s(R.string.backup_private), Icons.Outlined.Key) { actions.open(UiRoute(Page.KEY_OPERATION, "ana", KeyAction.BACKUP_PRIVATE.name)) }
                PrimaryButton(s(R.string.create_backup), Icons.Outlined.Backup, onClick = actions.preview)
            }
            Page.RESTORE -> {
                InfoCard(s(R.string.restore_hint))
                ActionRow(s(R.string.choose_backup), Icons.Outlined.FolderOpen, state.selectedFile.ifEmpty { "kryptopass-demo.kpb" }) { actions.open(UiRoute(Page.FILE_PICKER, context = "backup")) }
                InfoCard(s(R.string.restore_keys_hint), warning = true)
                ActionRow(s(R.string.import_key), Icons.Outlined.Key) { actions.open(UiRoute(Page.KEY_OPERATION, context = KeyAction.IMPORT.name)) }
                PrimaryButton(s(R.string.review_restore), Icons.AutoMirrored.Outlined.FactCheck) { actions.open(UiRoute(Page.RESTORE_REVIEW)) }
            }
            else -> {
                InfoCard(s(R.string.report_demo_notice))
                ValueCard(PreviewField(R.string.new_vault, "Bóveda restaurada · ejemplo"), actions)
                ValueCard(PreviewField(R.string.entries, "9"), actions)
                ValueCard(PreviewField(R.string.folders, "4"), actions)
                InfoCard(s(R.string.restore_new_vault_hint))
                PrimaryButton(s(R.string.restore_and_open), Icons.Outlined.Restore, onClick = actions.preview)
            }
        }
    }
}

@Composable
fun BrowserScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    var selected by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var unlink by remember { mutableStateOf(false) }
    PageBody {
        when (route.page) {
            Page.BROWSER -> {
                InfoCard(s(R.string.browser_demo_hint))
                SectionTitle(s(R.string.paired_browsers))
                ActionRow("Firefox · portátil de ejemplo", Icons.Outlined.Language, s(R.string.paired)) { unlink = true }
                PrimaryButton(s(R.string.browser_pairing), Icons.Outlined.AddLink) { actions.open(UiRoute(Page.BROWSER_PAIRING)) }
                SectionTitle(s(R.string.pending_requests))
                ActionRow("correo.example.test", Icons.Outlined.Password, s(R.string.fill_request)) { actions.open(UiRoute(Page.BROWSER_ACCESS)) }
                ActionRow(s(R.string.empty_title), Icons.Outlined.Inbox) { actions.open(UiRoute(Page.EMPTY, context = "browser")) }
            }
            Page.BROWSER_PAIRING -> {
                Icon(Icons.Outlined.Devices, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                Text(s(R.string.pairing_confirmation), style = MaterialTheme.typography.headlineSmall)
                ValueCard(PreviewField(R.string.browser, "Firefox · portátil de ejemplo"), actions)
                ValueCard(PreviewField(R.string.pairing_code, "123 456"), actions)
                InfoCard(s(R.string.pairing_hint), warning = true)
                PrimaryButton(s(R.string.pair_browser), Icons.Outlined.Link, onClick = actions.preview)
                OutlinedButton(onClick = actions.back, modifier = Modifier.fillMaxWidth()) { Text(s(R.string.reject_pairing)) }
            }
            else -> {
                InfoCard(s(R.string.fill_request_hint))
                ValueCard(PreviewField(R.string.requested_site, "https://correo.example.test"), actions)
                SearchField(query) { query = it }
                ChoiceOptions(listOf(s(R.string.all_entries), s(R.string.favorites), "Personal", "Trabajo"))
                SectionTitle(s(R.string.available_logins))
                val candidates = state.entries.filter { it.kind == EntryKind.LOGIN && !it.trashed && it.title.contains(query, true) }
                if (candidates.isEmpty()) EmptyPanel(s(R.string.no_matches), s(R.string.no_matches_hint), s(R.string.clear_search)) { query = "" }
                candidates.forEach { entry -> ChoiceRow(entry.title, selected == entry.id,
                    if (selected == entry.id) "ana@example.test" else s(R.string.select_to_see_username)) { selected = entry.id } }
                PrimaryButton(s(R.string.allow_fill), Icons.Outlined.Check, enabled = selected.isNotEmpty(), onClick = actions.preview)
                OutlinedButton(onClick = actions.back, modifier = Modifier.fillMaxWidth()) { Text(s(R.string.reject)) }
            }
        }
    }
    if (unlink) ConfirmDialog(s(R.string.unlink_browser), s(R.string.unlink_browser_hint), s(R.string.unlink), onDismiss = { unlink = false }, onConfirm = { unlink = false; actions.preview() })
}

@Composable
fun FilePickerScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    PageBody {
        InfoCard(s(R.string.file_picker_demo_hint))
        listOf("exportacion-demo.json", "exportacion-demo.zip", "exportacion-demo.pgp", "kryptopass-demo.kpb", "clave-publica-demo.asc", "clave-privada-demo.key", "codigo-qr-demo.png", "icono-demo.png").filter {
            route.context !in listOf("image", "qr") || it.endsWith(".png")
        }.forEach { name ->
            ActionRow(name, if (name.endsWith("png")) Icons.Outlined.Image else Icons.AutoMirrored.Outlined.InsertDriveFile, s(R.string.example_file)) {
                val editor = route.editorKey?.let { state.drafts[it] }
                val picker = route.selectionKey?.let { state.appearancePicks[it] }
                when {
                    picker != null -> picker.appearance = picker.appearance.copy(image = name)
                    editor != null -> editor.sourceFile = name
                    else -> state.selectedFile = name
                }
                actions.back()
            }
        }
    }
}

@Composable
fun PasswordGeneratorScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    var length by remember { mutableFloatStateOf(20f) }
    var exclusions by remember { mutableStateOf("") }
    var sample by remember { mutableIntStateOf(0) }
    PageBody {
        InfoCard(s(R.string.password_demo_hint))
        Text(listOf("DEMO-NoUsar-0000", "DEMO-NoUsar-1111", "DEMO-NoUsar-2222")[sample % 3], style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { SectionTitle(s(R.string.length)); Text(length.toInt().toString()) }
        Slider(length, { length = it }, valueRange = 8f..64f, steps = 55)
        listOf(R.string.lowercase, R.string.uppercase, R.string.numbers, R.string.symbols).forEach { label -> var checked by remember { mutableStateOf(true) }; ToggleRow(s(label), checked) { checked = it } }
        FormField(PreviewField(R.string.excluded_characters), exclusions, { exclusions = it })
        PrimaryButton(s(R.string.another_example), Icons.Outlined.Refresh) { sample++ }
        OutlinedButton(onClick = actions.preview, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text(s(R.string.copy)) }
        val editor = route.editorKey?.let { state.drafts[it] }
        val fieldIndex = route.context.toIntOrNull()
        if (editor != null && fieldIndex != null) PrimaryButton(s(R.string.use_example)) {
            editor.values[fieldIndex] = listOf("DEMO-NoUsar-0000", "DEMO-NoUsar-1111", "DEMO-NoUsar-2222")[sample % 3]
            actions.back()
        }
    }
}
