@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.security.SecureRandom
import org.kryptopass.android.R
import org.kryptopass.android.vault.EntryDraft
import org.kryptopass.android.vault.EntryDraftRules
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.LocalVaultEntryCodec
import org.kryptopass.android.vault.NormalizedIcon
import org.kryptopass.android.vault.VaultIcon

private val PASSWORD_ALPHABET =
    "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%^&*-_=+".toCharArray()

/**
 * Full-screen form to create or edit a login or note. The draft keeps what the form does not show
 * (history, unchanged TOTP, folder, icon unless changed, favorite, trash, heads); Desktop owns
 * folders. Save stays disabled until [EntryDraftRules.check] passes; a rejected save keeps the draft.
 */
@Composable
internal fun RealEntryEditor(
    entry: LocalVaultEntry,
    busy: Boolean,
    error: String?,
    iconImages: Map<String, android.graphics.Bitmap>,
    onPickImage: (android.net.Uri, (String) -> Unit, (NormalizedIcon?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onSave: (LocalVaultEntry, ByteArray?) -> Unit,
) {
    val extended = LocalKryptoColors.current
    val gate = LocalUnlockGate.current
    val initial = remember(entry) { EntryDraft.from(entry) }
    var draft by remember(entry) { mutableStateOf(initial) }
    var icon by remember(entry) { mutableStateOf(entry.icon) }
    var pickedIcon by remember(entry) { mutableStateOf<NormalizedIcon?>(null) }
    var iconError by remember(entry) { mutableStateOf<String?>(null) }
    var chooseTheme by remember(entry) { mutableStateOf(false) }
    var confirmDiscard by remember(entry) { mutableStateOf(false) }
    val check = remember(draft) { EntryDraftRules.check(draft) }
    val dirty = draft.differsFrom(initial) || icon != entry.icon
    val isNew = entry.revision == 0L && entry.expectedSyncHeads.isEmpty()
    val isLogin = draft.kind == LocalEntryKind.LOGIN
    fun requestClose() { if (dirty && !busy) confirmDiscard = true else if (!busy) onDismiss() }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPickImage(uri, { iconError = it }) { normalized ->
            if (normalized != null) {
                pickedIcon = normalized
                icon = VaultIcon.Image(normalized.sha256, LocalVaultEntryCodec.ICON_MEDIA_TYPE_PNG)
                iconError = null
            }
        }
    }
    val previewImages = pickedIcon?.let { iconImages + (it.sha256 to it.preview) } ?: iconImages
    val appearance = LocalVaultEntry(
        entry.id, 0, draft.title.ifBlank { "-" }, entry.kind,
        urls = if (isLogin) draft.urls.map(String::trim).filter(String::isNotEmpty) else emptyList(), icon = icon,
    ).badgeAppearance(previewImages)
    val iconLabel = when (val current = icon) {
        null, is VaultIcon.Favicon -> "Automático"
        is VaultIcon.Theme -> EntryThemeIcons.find { it.name == current.name.removeSuffix("-symbolic") }?.label ?: "Integrado"
        is VaultIcon.Image -> "Imagen"
        VaultIcon.Unsupported -> "No compatible"
    }

    Dialog(
        onDismissRequest = ::requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = ::requestClose, enabled = !busy) { Icon(Icons.Outlined.Close, "Cerrar") }
                    Text(
                        if (isNew) "Nuevo elemento" else "Editar elemento",
                        style = MaterialTheme.typography.titleLarge, color = extended.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy && check.valid && (dirty || isNew),
                        onClick = {
                            gate.requestUnlock("Desbloquea la bóveda para guardar") {
                                onSave(
                                    EntryDraftRules.apply(entry, draft, check, icon),
                                    pickedIcon?.takeIf { (icon as? VaultIcon.Image)?.sha256 == it.sha256 }?.png,
                                )
                            }
                        },
                    ) { Text(if (busy) "Guardando…" else "Guardar cifrado") }
                }
                Box(Modifier.weight(1f)) {
                    PageBody {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            EntryBadge(entry.kind.toEntryKind(), appearance = appearance, title = draft.title)
                            Column(Modifier.weight(1f)) {
                                Text(if (isLogin) "Acceso" else "Nota", style = MaterialTheme.typography.titleMedium, color = extended.textPrimary)
                                Text(iconLabel, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { chooseTheme = true }) { Text("Icono integrado") }
                            TextButton(enabled = !busy, onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }) { Text("Foto") }
                            TextButton(enabled = !busy && icon != null, onClick = { icon = null; pickedIcon = null }) { Text("Automático") }
                        }
                        iconError?.let { ErrorText(it) }
                        FormField(PreviewField(R.string.title, customLabel = "Título"), draft.title,
                            { draft = draft.copy(title = it) }, enabled = !busy, error = check.errors["title"])
                        if (isLogin) {
                            FormField(PreviewField(R.string.title, customLabel = "Usuario"), draft.username,
                                { draft = draft.copy(username = it) }, enabled = !busy, error = check.errors["username"])
                            FormField(PreviewField(R.string.password, secret = true), draft.password,
                                { draft = draft.copy(password = it) }, enabled = !busy, error = check.errors["password"])
                            TextButton(onClick = { draft = draft.copy(password = generatePassword()) }, enabled = !busy) {
                                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Generar contraseña")
                            }
                            SectionTitle("Sitios web")
                            draft.urls.forEachIndexed { index, url ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    FormField(PreviewField(R.string.websites, customLabel = "Sitio web"), url, { value ->
                                        draft = draft.copy(urls = draft.urls.toMutableList().also { it[index] = value })
                                    }, Modifier.weight(1f), enabled = !busy)
                                    HintIconButton("Quitar", Icons.Outlined.Close, enabled = !busy) {
                                        draft = draft.copy(urls = draft.urls.filterIndexed { i, _ -> i != index })
                                    }
                                }
                            }
                            check.errors["urls"]?.let { ErrorText(it) }
                            TextButton(enabled = !busy && draft.urls.size < EntryDraft.MAX_URLS, onClick = { draft = draft.copy(urls = draft.urls + "") }) {
                                Icon(Icons.Outlined.Add, null); Text("Agregar sitio web")
                            }
                            SectionTitle("Código de un solo uso (TOTP)")
                            FormField(
                                PreviewField(R.string.title, secret = true, customLabel = "Secreto o enlace otpauth://"),
                                draft.totpInput, { draft = draft.copy(totpInput = it) },
                                enabled = !busy, error = check.errors["totp"],
                            )
                            if (draft.totpInput.isNotEmpty()) TextButton(enabled = !busy, onClick = { draft = draft.copy(totpInput = "") }) {
                                Text("Quitar TOTP")
                            }
                        } else {
                            MarkdownEditor("Contenido", draft.body, enabled = !busy) { draft = draft.copy(body = it) }
                            check.errors["body"]?.let { ErrorText(it) }
                        }
                        FormField(PreviewField(R.string.notes, multiline = true), draft.notes,
                            { draft = draft.copy(notes = it) }, enabled = !busy, error = check.errors["notes"])
                        check.errors["kind"]?.let { ErrorText(it) }
                        error?.let { ErrorText(it) }
                    }
                }
            }
        }
    }
    if (confirmDiscard) ConfirmDialog(
        "¿Descartar los cambios?", "Lo que escribiste no se ha guardado.", "Descartar",
        onDismiss = { confirmDiscard = false },
        onConfirm = { confirmDiscard = false; onDismiss() },
    )
    if (chooseTheme) AlertDialog(
        onDismissRequest = { chooseTheme = false },
        title = { Text("Icono integrado") },
        text = {
            LazyVerticalGrid(columns = GridCells.Adaptive(56.dp), modifier = Modifier.heightIn(max = 360.dp)) {
                items(EntryThemeIcons) { option ->
                    IconButton(onClick = {
                        icon = VaultIcon.Theme(themeNameForPicker(option.name))
                        pickedIcon = null
                        chooseTheme = false
                    }) { Icon(option.icon, contentDescription = option.label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { chooseTheme = false }) { Text("Cerrar") } },
    )
}

@Composable
private fun ErrorText(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

private fun generatePassword(length: Int = 20): String {
    val random = SecureRandom()
    return String(CharArray(length) { PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.size)] })
}
