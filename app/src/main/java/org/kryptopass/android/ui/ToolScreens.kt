@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.android.security.ClipboardCleanupPreferences
import org.kryptopass.android.security.PassphraseLanguage
import org.kryptopass.android.security.PassphraseOptions
import org.kryptopass.android.security.PassphraseSeparator
import org.kryptopass.android.security.PassphraseWordList
import org.kryptopass.android.security.PasswordGenerator
import org.kryptopass.android.security.PasswordOptions
import org.kryptopass.android.security.PasswordStrength
import org.kryptopass.android.security.PasswordStrengthMeter
import org.kryptopass.android.security.SensitiveClipboard
import kotlin.math.roundToInt

@Composable
fun ToolsScreen(actions: UiActions, scrollState: ScrollState = rememberScrollState()) {
    val extended = LocalKryptoColors.current
    PageBody(scrollState = scrollState) {
        Text("Herramientas de bóveda y seguridad", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = extended.textPrimary)
        ActionRow("Generador de contraseñas", Icons.Outlined.Key, "Genera claves seguras, aleatorias y personalizadas") { actions.open(UiRoute(Page.PASSWORD_GENERATOR)) }
        ActionRow("Dispositivos vinculados", Icons.Outlined.Devices, "Conecta Android con tus otros equipos") { actions.open(UiRoute(Page.DEVICES)) }
        ActionRow("Importar clave OpenPGP", Icons.Outlined.VpnKey, "Añade una identidad desde un archivo") { actions.open(UiRoute(Page.KEY_IMPORT)) }
        SectionTitle("Funciones pendientes en Android")
        Text("Estas funciones todavía no operan sobre tu bóveda en este teléfono.", color = extended.textSecondary)
        ActionRow("Importar datos", Icons.Outlined.FileDownload, "Pendiente en Android") { actions.open(UiRoute(Page.IMPORT)) }
        ActionRow("Crear copia de seguridad", Icons.Outlined.Save, "Pendiente en Android") { actions.open(UiRoute(Page.BACKUP)) }
        ActionRow("Restaurar copia", Icons.Outlined.Restore, "Pendiente en Android") { actions.open(UiRoute(Page.RESTORE)) }
        ActionRow("Extensión de navegador", Icons.Outlined.Language, "Pendiente en Android") { actions.open(UiRoute(Page.BROWSER)) }
        ActionRow("Contactos OpenPGP", Icons.Outlined.Person, "Pendiente en Android") { actions.open(UiRoute(Page.CONTACTS)) }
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

private enum class GeneratorMode { RANDOM, PASSPHRASE }

@Composable
fun PasswordGeneratorScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val extended = LocalKryptoColors.current
    val context = LocalContext.current

    var mode by remember { mutableStateOf(GeneratorMode.RANDOM) }
    var length by remember { mutableIntStateOf(PasswordGenerator.DEFAULT_LENGTH) }
    var lower by remember { mutableStateOf(true) }
    var upper by remember { mutableStateOf(true) }
    var digits by remember { mutableStateOf(true) }
    var symbols by remember { mutableStateOf(true) }
    var excludeConfusing by remember { mutableStateOf(true) }
    var wordCount by remember { mutableIntStateOf(PasswordGenerator.DEFAULT_WORD_COUNT) }
    var wordLanguage by remember { mutableStateOf(PassphraseLanguage.SPANISH) }
    var separator by remember { mutableStateOf(PassphraseSeparator.HYPHEN) }
    var capitalize by remember { mutableStateOf(false) }
    var regenerate by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(true) }

    val activeSets = listOf(lower, upper, digits, symbols).count { it }
    val randomOptions = remember(length, lower, upper, digits, symbols, excludeConfusing) {
        PasswordOptions(
            length = length,
            lowercase = lower,
            uppercase = upper,
            digits = digits,
            symbols = symbols,
            excludeConfusing = excludeConfusing,
        )
    }
    val passphraseOptions = remember(wordCount, separator, capitalize) {
        PassphraseOptions(wordCount = wordCount, separator = separator, capitalize = capitalize)
    }
    val wordList = remember(wordLanguage) { PassphraseWordList.load(context, wordLanguage) }
    val password = remember(mode, randomOptions, passphraseOptions, wordLanguage, regenerate) {
        when (mode) {
            GeneratorMode.RANDOM -> PasswordGenerator.generate(randomOptions)
            GeneratorMode.PASSPHRASE -> PasswordGenerator.generatePassphrase(passphraseOptions, wordList)
        }
    }
    val entropyBits = remember(mode, randomOptions, passphraseOptions, wordLanguage) {
        when (mode) {
            GeneratorMode.RANDOM -> PasswordGenerator.entropyBits(randomOptions)
            GeneratorMode.PASSPHRASE -> PasswordGenerator.passphraseEntropyBits(passphraseOptions, wordList.size)
        }
    }
    val strength by produceState<PasswordStrength?>(initialValue = null, password) {
        value = withContext(Dispatchers.Default) { PasswordStrengthMeter.measure(password) }
    }

    val currentStrength = strength
    val strengthUi = passwordStrengthUi(currentStrength, extended.isDark)
    val strengthLabel = s(strengthUi.label)
    val entropyText = s(R.string.generator_entropy, entropyBits)
    val progress = if (currentStrength == null) 0.04f else ((currentStrength.score + 1) / 5f).coerceIn(0.2f, 1f)
    val visibilityLabel = s(if (revealed) R.string.generator_hide else R.string.generator_show)
    val cleanupSeconds = ClipboardCleanupPreferences.getSeconds(context)
    val clipboardNote = if (cleanupSeconds == ClipboardCleanupPreferences.NEVER) {
        s(R.string.generator_clipboard_note_off)
    } else {
        s(R.string.generator_clipboard_note, cleanupSeconds)
    }
    val copiedMessage = s(R.string.generator_copied)
    val appliedMessage = s(R.string.generator_applied)
    val outputTitle = s(
        if (mode == GeneratorMode.RANDOM) R.string.generator_title else R.string.generator_title_passphrase,
    )
    val regenerateLabel = s(
        if (mode == GeneratorMode.RANDOM) R.string.generator_regenerate else R.string.generator_regenerate_passphrase,
    )
    val sliderColors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
    )

    PageBody {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KryptoFilterChip(
                selected = mode == GeneratorMode.RANDOM,
                onClick = { mode = GeneratorMode.RANDOM },
                label = s(R.string.generator_mode_random),
                icon = Icons.Outlined.Password,
            )
            KryptoFilterChip(
                selected = mode == GeneratorMode.PASSPHRASE,
                onClick = { mode = GeneratorMode.PASSPHRASE },
                label = s(R.string.generator_mode_passphrase),
                icon = Icons.Outlined.AutoAwesome,
            )
        }

        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = outputTitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = extended.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { revealed = !revealed },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = visibilityLabel,
                            tint = extended.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (extended.isDark) Color(0xFF121214) else Color(0xFFF3F2F8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        SelectionContainer {
                            Text(
                                text = if (revealed) password else "•".repeat(password.length),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 17.sp,
                                lineHeight = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = extended.textPrimary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = s(R.string.generator_strength, strengthLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = strengthUi.color,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = entropyText,
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textSecondary,
                    )
                }

                Box(
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                        .background(extended.cardBorder, RoundedCornerShape(3.dp)),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(progress).fillMaxHeight()
                            .background(strengthUi.color, RoundedCornerShape(3.dp)),
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { regenerate++ },
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.widthIn(min = 140.dp).weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(regenerateLabel, textAlign = TextAlign.Center)
                    }
                    Button(
                        onClick = {
                            SensitiveClipboard.copy(context, password, cleanupSeconds)
                            actions.notify(copiedMessage)
                        },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = extended.accent),
                        modifier = Modifier.widthIn(min = 140.dp).weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s(R.string.copy), fontWeight = FontWeight.SemiBold)
                    }
                }

                Text(
                    text = clipboardNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textSecondary,
                )
            }
        }

        when (mode) {
            GeneratorMode.RANDOM -> KryptoCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = s(R.string.generator_length),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                        ValuePill(length.toString())
                    }

                    Slider(
                        value = length.toFloat(),
                        onValueChange = {
                            length = it.roundToInt().coerceIn(PasswordGenerator.MIN_LENGTH, PasswordGenerator.MAX_LENGTH)
                        },
                        valueRange = PasswordGenerator.MIN_LENGTH.toFloat()..PasswordGenerator.MAX_LENGTH.toFloat(),
                        steps = PasswordGenerator.MAX_LENGTH - PasswordGenerator.MIN_LENGTH - 1,
                        colors = sliderColors,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(12, 16, 20, 24, 32, 48, 64).forEach { preset ->
                            KryptoFilterChip(
                                selected = length == preset,
                                onClick = { length = preset },
                                label = preset.toString(),
                            )
                        }
                    }

                    HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))

                    ToggleRow(
                        s(R.string.generator_lowercase), lower,
                        enabled = !lower || activeSets > 1,
                    ) { lower = it }
                    ToggleRow(
                        s(R.string.generator_uppercase), upper,
                        enabled = !upper || activeSets > 1,
                    ) { upper = it }
                    ToggleRow(
                        s(R.string.generator_numbers), digits,
                        enabled = !digits || activeSets > 1,
                    ) { digits = it }
                    ToggleRow(
                        s(R.string.generator_symbols), symbols,
                        enabled = !symbols || activeSets > 1,
                    ) { symbols = it }
                    ToggleRow(
                        s(R.string.generator_exclude_confusing), excludeConfusing,
                    ) { excludeConfusing = it }
                }
            }

            GeneratorMode.PASSPHRASE -> KryptoCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = s(R.string.generator_word_count),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                        ValuePill(wordCount.toString())
                    }

                    Slider(
                        value = wordCount.toFloat(),
                        onValueChange = {
                            wordCount = it.roundToInt().coerceIn(
                                PasswordGenerator.MIN_WORD_COUNT,
                                PasswordGenerator.MAX_WORD_COUNT,
                            )
                        },
                        valueRange = PasswordGenerator.MIN_WORD_COUNT.toFloat()..PasswordGenerator.MAX_WORD_COUNT.toFloat(),
                        steps = PasswordGenerator.MAX_WORD_COUNT - PasswordGenerator.MIN_WORD_COUNT - 1,
                        colors = sliderColors,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        (PasswordGenerator.MIN_WORD_COUNT..PasswordGenerator.MAX_WORD_COUNT).forEach { preset ->
                            KryptoFilterChip(
                                selected = wordCount == preset,
                                onClick = { wordCount = preset },
                                label = preset.toString(),
                            )
                        }
                    }

                    HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))

                    Text(
                        text = s(R.string.generator_word_list),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = extended.textPrimary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KryptoFilterChip(
                            selected = wordLanguage == PassphraseLanguage.SPANISH,
                            onClick = { wordLanguage = PassphraseLanguage.SPANISH },
                            label = s(R.string.generator_word_list_spanish),
                        )
                        KryptoFilterChip(
                            selected = wordLanguage == PassphraseLanguage.ENGLISH,
                            onClick = { wordLanguage = PassphraseLanguage.ENGLISH },
                            label = s(R.string.generator_word_list_english),
                        )
                    }

                    HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))

                    Text(
                        text = s(R.string.generator_separator),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = extended.textPrimary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KryptoFilterChip(
                            selected = separator == PassphraseSeparator.HYPHEN,
                            onClick = { separator = PassphraseSeparator.HYPHEN },
                            label = s(R.string.generator_separator_hyphen),
                        )
                        KryptoFilterChip(
                            selected = separator == PassphraseSeparator.SPACE,
                            onClick = { separator = PassphraseSeparator.SPACE },
                            label = s(R.string.generator_separator_space),
                        )
                        KryptoFilterChip(
                            selected = separator == PassphraseSeparator.DOT,
                            onClick = { separator = PassphraseSeparator.DOT },
                            label = s(R.string.generator_separator_dot),
                        )
                        KryptoFilterChip(
                            selected = separator == PassphraseSeparator.NONE,
                            onClick = { separator = PassphraseSeparator.NONE },
                            label = s(R.string.generator_separator_none),
                        )
                    }

                    HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))

                    ToggleRow(s(R.string.generator_capitalize), capitalize) { capitalize = it }
                }
            }
        }

        val editor = route.editorKey?.let { state.drafts[it] }
        val fieldIndex = route.context.toIntOrNull()
        if (editor != null && fieldIndex != null && fieldIndex in editor.values.indices) {
            PrimaryButton(
                label = s(R.string.generator_use_in_entry),
                icon = Icons.Outlined.Check,
            ) {
                editor.values[fieldIndex] = password
                actions.notify(appliedMessage)
                actions.back()
            }
        }
        Spacer(Modifier.height(88.dp))
    }
}

@Composable
private fun ValuePill(value: String) {
    val extended = LocalKryptoColors.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (extended.isDark) Color(0xFF1E3A8A).copy(alpha = 0.5f) else Color(0xFFDCE2F9),
    ) {
        Text(
            text = value,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = if (extended.isDark) Color(0xFF93C5FD) else Color(0xFF1E3A8A),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private data class PasswordStrengthUi(@StringRes val label: Int, val color: Color)

private fun passwordStrengthUi(strength: PasswordStrength?, isDark: Boolean): PasswordStrengthUi {
    val score = strength?.score ?: 0
    val label = when (score) {
        0 -> R.string.generator_strength_very_low
        1 -> R.string.generator_strength_low
        2 -> R.string.generator_strength_medium
        3 -> R.string.generator_strength_high
        else -> R.string.generator_strength_very_high
    }
    val color = when (score) {
        0 -> if (isDark) Color(0xFFF87171) else Color(0xFFDC2626)
        1 -> if (isDark) Color(0xFFFB923C) else Color(0xFFEA580C)
        2 -> if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
        3 -> if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
        else -> if (isDark) Color(0xFF34D399) else Color(0xFF059669)
    }
    return PasswordStrengthUi(label, color)
}
