package org.kryptopass.android.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.LocalVaultEntryCodec
import org.kryptopass.android.vault.NormalizedIcon
import org.kryptopass.android.vault.VaultIcon
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import java.util.UUID
import kotlin.coroutines.resume

/** Foreground UI for the real encrypted repository; screen fields are never saveable state. */
@Composable
fun LocalVaultScreen(
    controller: LocalVaultController,
    keyOnly: Boolean = false,
    editorRequest: Int = 0,
    manualImport: Boolean = false,
    openManualImport: () -> Unit = {},
    openDevices: () -> Unit = {},
    openKeys: () -> Unit = {},
    notify: (String) -> Unit = {},
    detailEntryId: String? = null,
    openDetail: (String) -> Unit = {},
) {
    val snapshot by controller.state.collectAsState()
    val context = LocalContext.current
    val activity = remember(context) { context.fragmentActivity() }
    val owner = LocalLifecycleOwner.current
    var unlockDialog by remember { mutableStateOf(false) }
    var chooseKind by remember { mutableStateOf(false) }
    var handledEditorRequest by remember { mutableIntStateOf(editorRequest) }
    var editor by remember { mutableStateOf<LocalVaultEntry?>(null) }
    val importing = snapshot.importCandidate != null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.stageImport(uri)
    }
    val authenticate: AuthenticateVault = { crypto -> authenticateVault(activity, crypto) }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                unlockDialog = false
                editor = null
                chooseKind = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(snapshot.unlocked) {
        if (!snapshot.unlocked) { editor = null; chooseKind = false }
        else unlockDialog = false
    }
    LaunchedEffect(editorRequest) {
        if (editorRequest != handledEditorRequest) {
            handledEditorRequest = editorRequest
            if (snapshot.unlocked && !snapshot.busy) chooseKind = true
        }
    }

    val showRealVault = !keyOnly && snapshot.unlocked && snapshot.key != null
    val openEntry = detailEntryId?.let { id -> snapshot.entries.find { it.id == id && !it.isTombstone } }
    if (showRealVault && openEntry != null) {
        RealEntryDetail(
            openEntry, snapshot.busy, snapshot.error,
            onEdit = { editor = openEntry },
            onSave = { controller.save(it) },
            iconImages = snapshot.iconImages,
        )
    } else if (showRealVault) {
        RealVaultList(
            snapshot.entries, snapshot.unsupportedEntryCount, snapshot.busy, snapshot.error,
            onOpen = { openDetail(it.id) },
            iconImages = snapshot.iconImages,
        )
    } else if (keyOnly && !manualImport && snapshot.key != null) {
        RealKeyList(snapshot.key!!, notify = notify, openDevices = openDevices)
    } else PageBody {
        if (!snapshot.ready && snapshot.error == null) CircularProgressIndicator()
        // With a stored key, errors come from unlocking and belong to the unlock dialog.
        val pageError = snapshot.error.takeIf { snapshot.key == null }
        pageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (pageError != null) {
            TextButton(onClick = { controller.refresh() }, enabled = !snapshot.busy) { Text("Volver a cargar") }
        }
        val key = snapshot.key
        if ((key == null || manualImport) && snapshot.ready && snapshot.error == null) {
            when {
                manualImport -> {
                    LocalVaultStatePanel(
                        icon = Icons.Outlined.FileDownload,
                        title = if (snapshot.keys.isEmpty()) "Importar una clave" else "Añadir otra clave",
                        message = if (snapshot.keys.isEmpty()) {
                            "Selecciona tu archivo de clave privada OpenPGP protegido con contraseña."
                        } else {
                            "Este teléfono guarda ${snapshot.keys.size} clave(s). Selecciona otro archivo con una sola identidad " +
                                "para añadirla; ninguna clave guardada se sustituye."
                        },
                        action = "Elegir archivo", enabled = !snapshot.busy,
                        onAction = { picker.launch(arrayOf("*/*")) },
                    )
                }
                keyOnly -> {
                    LocalVaultStatePanel(
                        icon = Icons.Outlined.Key,
                        title = "Todavía no hay claves",
                        message = "Todavía no hay claves en este teléfono. Importa la que usas en Desktop.",
                        action = "Importar desde archivo", enabled = !snapshot.busy,
                        onAction = openManualImport,
                    )
                    ActionRow(
                        title = "Dispositivos vinculados",
                        subtitle = "Gestiona la conexión con tu Desktop",
                        onClick = openDevices,
                    )
                }
                // Without a private key the items cannot be opened, which is not the same as having none.
                else -> {
                    LocalVaultStatePanel(
                        icon = Icons.Outlined.Key,
                        title = "Este teléfono no tiene ninguna clave",
                        message = "Tus elementos siguen guardados. Añade una clave para abrirlos.",
                        action = "Importar desde archivo", enabled = !snapshot.busy,
                        onAction = openManualImport,
                    )
                    ActionRow(
                        title = "Recibir mi clave desde Desktop",
                        subtitle = "Desde tus dispositivos vinculados",
                        onClick = openDevices,
                    )
                }
            }
        } else if (key != null) {
            if (keyOnly) {
                // RealKeyList shows a stored key; only the manual import path reaches here.
            } else if (!snapshot.unlocked) {
                Spacer(Modifier.height(32.dp))
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Icon(Icons.Outlined.Lock, null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Tu bóveda, en pausa", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    Text(
                        "Desbloquea tus claves para ver tus elementos",
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    )
                    PrimaryButton("Desbloquear bóveda", Icons.Outlined.LockOpen, enabled = !snapshot.busy) {
                        unlockDialog = true
                    }
                }
            } else {
                TextButton(onClick = { controller.lock() }, enabled = !snapshot.busy) {
                    Icon(Icons.Outlined.Lock, null)
                    Text("Bloquear bóveda")
                }
            }
        }
    }

    if (chooseKind && snapshot.unlocked) TypeChooserBottomSheet(
        onDismissRequest = { chooseKind = false },
        enabledKinds = setOf(EntryKind.LOGIN, EntryKind.NOTE),
        onSelectKind = { kind ->
            val localKind = when (kind) {
                EntryKind.LOGIN -> LocalEntryKind.LOGIN
                EntryKind.NOTE -> LocalEntryKind.NOTE
                else -> null
            }
            if (localKind != null && !snapshot.busy) {
                chooseKind = false
                editor = LocalVaultEntry(UUID.randomUUID().toString(), 0, "", localKind)
            }
        },
    )
    if ((importing || unlockDialog) && !snapshot.unlocked) {
        UnlockPassphraseDialog(
            importing = importing,
            busy = snapshot.busy,
            error = snapshot.error,
            onDismiss = { unlockDialog = false; if (importing) controller.cancelImport() },
        ) { passphrase ->
            if (importing) controller.importKey(passphrase, authenticate)
            else controller.unlock(passphrase, authenticate)
        }
    }
    editor?.takeIf { snapshot.unlocked }?.let { entry ->
        LocalEntryEditor(
            entry, snapshot.busy, snapshot.error,
            iconImages = snapshot.iconImages,
            onPickImage = { uri, onError, onResult -> controller.normalizeIcon(uri, onError, onResult) },
            onDismiss = { editor = null },
        ) { updated, iconPng ->
            controller.save(updated, iconPng) { editor = null }
        }
    }
}

/** Empty and locked states share the app's card styling without exposing setup diagnostics. */
@Composable
private fun LocalVaultStatePanel(
    icon: ImageVector,
    title: String,
    message: String,
    action: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    KryptoCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = onAction, enabled = enabled) { Text(action) }
        }
    }
}

@Composable
private fun LocalEntryEditor(
    entry: LocalVaultEntry, busy: Boolean, error: String?,
    iconImages: Map<String, android.graphics.Bitmap>,
    onPickImage: (android.net.Uri, (String) -> Unit, (NormalizedIcon?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onSave: (LocalVaultEntry, ByteArray?) -> Unit,
) {
    var title by remember(entry) { mutableStateOf(entry.title) }
    var username by remember(entry) { mutableStateOf(entry.username) }
    var password by remember(entry) { mutableStateOf(entry.password) }
    var urls by remember(entry) { mutableStateOf(entry.urls.joinToString("\n")) }
    var value by remember(entry) { mutableStateOf(entry.value) }
    var notes by remember(entry) { mutableStateOf(entry.notes) }
    var icon by remember(entry) { mutableStateOf(entry.icon) }
    var pickedIcon by remember(entry) { mutableStateOf<NormalizedIcon?>(null) }
    var iconError by remember(entry) { mutableStateOf<String?>(null) }
    var chooseTheme by remember(entry) { mutableStateOf(false) }
    // The system photo picker needs no storage permission; the image stays in memory.
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPickImage(uri, { iconError = it }) { normalized ->
            if (normalized != null) {
                pickedIcon = normalized
                icon = VaultIcon.Image(normalized.sha256, LocalVaultEntryCodec.ICON_MEDIA_TYPE_PNG)
                iconError = null
            }
        }
    }
    val badgeKind = when (entry.kind) {
        LocalEntryKind.LOGIN -> EntryKind.LOGIN
        LocalEntryKind.NOTE -> EntryKind.NOTE
        LocalEntryKind.UNSUPPORTED -> EntryKind.CUSTOM
    }
    val previewImages = pickedIcon?.let { iconImages + (it.sha256 to it.preview) } ?: iconImages
    val preview = LocalVaultEntry(
        entry.id, 0, title.ifBlank { "-" }, entry.kind,
        urls = if (entry.kind == LocalEntryKind.LOGIN) urls.lines().map(String::trim).filter(String::isNotEmpty) else emptyList(),
        icon = icon,
    ).badgeAppearance(previewImages)
    val iconLabel = when (val current = icon) {
        null, is VaultIcon.Favicon -> "Automático"
        is VaultIcon.Theme -> EntryThemeIcons.find { it.name == current.name.removeSuffix("-symbolic") }?.label ?: "Integrado"
        is VaultIcon.Image -> "Imagen"
        VaultIcon.Unsupported -> "No compatible"
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (entry.revision == 0L) "Nuevo elemento" else "Editar elemento") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { if (it.length <= 512) title = it }, label = { Text("Título") }, enabled = !busy)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    KindBadge(badgeKind, appearance = preview, size = 40.dp, radius = 12.dp)
                    Column {
                        Text("Icono", style = MaterialTheme.typography.labelLarge)
                        Text(iconLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !busy, onClick = { chooseTheme = true }) { Text("Integrado") }
                    TextButton(enabled = !busy, onClick = {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text("Foto") }
                    TextButton(enabled = !busy && icon != null, onClick = { icon = null; pickedIcon = null }) { Text("Automático") }
                }
                iconError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (entry.kind == LocalEntryKind.LOGIN) {
                    OutlinedTextField(username, { if (it.length <= 65536) username = it }, label = { Text("Usuario") }, enabled = !busy)
                    OutlinedTextField(password, { if (it.length <= 65536) password = it }, label = { Text("Contraseña") }, visualTransformation = PasswordVisualTransformation(), enabled = !busy)
                    OutlinedTextField(urls, { if (it.length <= 65536) urls = it }, label = { Text("Sitios web, uno por línea") }, enabled = !busy)
                } else OutlinedTextField(value, { if (it.length <= 512 * 1024) value = it }, label = { Text("Contenido") }, minLines = 4, enabled = !busy)
                OutlinedTextField(notes, { if (it.length <= 256 * 1024) notes = it }, label = { Text("Notas") }, enabled = !busy)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank(), onClick = {
                onSave(LocalVaultEntry(
                    entry.id, entry.revision, title, entry.kind, username, password,
                    urls.lines().map(String::trim).filter(String::isNotEmpty), value, notes,
                    entry.favorite, entry.trashed,
                    entry.expectedSyncHeads, entry.contentSupported, entry.hasConflict, entry.isTombstone,
                    entry.folder, icon, entry.keyFingerprint,
                ), pickedIcon?.takeIf { (icon as? VaultIcon.Image)?.sha256 == it.sha256 }?.png)
            }) { Text("Guardar cifrado") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } },
    )
    if (chooseTheme) AlertDialog(
        onDismissRequest = { chooseTheme = false },
        title = { Text("Icono integrado") },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(56.dp),
                modifier = Modifier.heightIn(max = 360.dp),
            ) {
                items(EntryThemeIcons) { option ->
                    IconButton(onClick = {
                        icon = VaultIcon.Theme(themeNameForPicker(option.name))
                        pickedIcon = null
                        chooseTheme = false
                    }) {
                        Icon(option.icon, contentDescription = option.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { chooseTheme = false }) { Text("Cerrar") } },
    )
}

internal tailrec fun Context.fragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.fragmentActivity()
    else -> null
}

internal suspend fun authenticateVault(activity: FragmentActivity?, crypto: BiometricPrompt.CryptoObject): javax.crypto.Cipher? {
    if (activity == null) return null
    return suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                android.util.Log.i("KryptoPassVault", "Biometric succeeded cipher=${result.cryptoObject?.cipher != null}")
                if (continuation.isActive) continuation.resume(result.cryptoObject?.cipher)
            }
            override fun onAuthenticationFailed() {
                android.util.Log.i("KryptoPassVault", "Biometric not recognized, prompt stays open")
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                android.util.Log.w("KryptoPassVault", "Biometric error code=$errorCode")
                if (continuation.isActive) continuation.resume(null)
            }
        })
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Acceder a tu clave OpenPGP")
            .setAllowedAuthenticators(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancelar")
            .build()
        try {
            android.util.Log.i("KryptoPassVault", "Biometric prompt shown")
            prompt.authenticate(info, crypto)
        } catch (error: Exception) {
            android.util.Log.w("KryptoPassVault", "Biometric prompt could not start", error)
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
