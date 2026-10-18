@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
fun ToolsScreen(actions: UiActions) {
    val extended = LocalKryptoColors.current
    PageBody {
        Text("Herramientas de bóveda y seguridad", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = extended.textPrimary)
        ActionRow("Generador de contraseñas", Icons.Outlined.Key, "Genera claves seguras, aleatorias y personalizadas") { actions.open(UiRoute(Page.PASSWORD_GENERATOR)) }
        ActionRow("Importar datos", Icons.Outlined.FileDownload, "Migra contraseñas desde Proton Pass, Bitwarden o ZIP") { actions.open(UiRoute(Page.IMPORT)) }
        ActionRow("Crear copia de seguridad", Icons.Outlined.Save, "Exporta tu bóveda cifrada a un archivo seguro") { actions.open(UiRoute(Page.BACKUP)) }
        ActionRow("Restaurar copia", Icons.Outlined.Restore, "Recupera tus datos desde una copia existente") { actions.open(UiRoute(Page.RESTORE)) }
        ActionRow("Extensión de navegador", Icons.Outlined.Language, "Conexión local y autorrelleno en Chrome/Firefox") { actions.open(UiRoute(Page.BROWSER)) }
        ActionRow("Contactos OpenPGP", Icons.Outlined.Person, "Libreta de claves públicas para compartir accesos") { actions.open(UiRoute(Page.CONTACTS)) }
        Spacer(Modifier.height(88.dp))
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
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    var length by remember { mutableFloatStateOf(20f) }
    var sample by remember { mutableIntStateOf(0) }
    var lower by remember { mutableStateOf(true) }
    var upper by remember { mutableStateOf(true) }
    var digits by remember { mutableStateOf(true) }
    var symbols by remember { mutableStateOf(true) }
    var excludeConfusing by remember { mutableStateOf(true) }

    val passwords = listOf(
        "K9#mQ2\$vL8!zW4*pT7@bX1",
        "R5!xP9#kL2\$mN8@qW3*zV6",
        "A7*yB3!mC9#kD2\$eF8@gH4",
        "Z1@wX5#vU9*tS3!rQ7\$pM2",
    )
    val currentPassword = passwords[sample % passwords.size]

    PageBody {
        // Card 1: Password Display & Actions
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "CONTRASEÑA GENERADA",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = extended.textSecondary,
                )
                val passBoxBg = if (isDark) Color(0xFF121214) else Color(0xFFF3F2F8)
                val strengthBg = if (isDark) Color(0xFF132D1E) else Color(0xFFE6F4EA)
                val strengthTextColor = if (isDark) Color(0xFF6EE7B7) else Color(0xFF1E8E3E)

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = passBoxBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = currentPassword,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = extended.textPrimary,
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = strengthBg,
                ) {
                    Text(
                        text = "Seguridad: Muy alta (128 bits)",
                        style = MaterialTheme.typography.labelSmall,
                        color = strengthTextColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { sample++ },
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Otra contraseña", fontSize = 12.sp, maxLines = 1)
                    }
                    Button(
                        onClick = actions.preview,
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = extended.accent),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, null, modifier = Modifier.size(18.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("Copiar", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Card 2: Configuration & Parameters
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Longitud de la contraseña",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = extended.textPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isDark) Color(0xFF1E3A8A).copy(alpha = 0.5f) else Color(0xFFDCE2F9),
                    ) {
                        Text(
                            text = length.toInt().toString(),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (isDark) Color(0xFF93C5FD) else Color(0xFF1E3A8A),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Slider(
                    value = length,
                    onValueChange = { length = it },
                    valueRange = 8f..64f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF3B7BFF),
                        activeTrackColor = Color(0xFF3B7BFF),
                    ),
                )
                HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))
                ToggleRow("Letras minúsculas (a-z)", lower) { lower = it }
                ToggleRow("Letras mayúsculas (A-Z)", upper) { upper = it }
                ToggleRow("Números (0-9)", digits) { digits = it }
                ToggleRow("Símbolos especiales (!@#$...)", symbols) { symbols = it }
                ToggleRow("Excluir caracteres confusos (l, 1, I, O, 0)", excludeConfusing) { excludeConfusing = it }
            }
        }

        val editor = route.editorKey?.let { state.drafts[it] }
        val fieldIndex = route.context.toIntOrNull()
        if (editor != null && fieldIndex != null) {
            PrimaryButton(
                label = "Usar en el elemento",
                icon = Icons.Outlined.Check,
            ) {
                editor.values[fieldIndex] = currentPassword
                actions.back()
            }
        }
        Spacer(Modifier.height(88.dp))
    }
}
