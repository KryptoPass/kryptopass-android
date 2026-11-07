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
    closeDetail: () -> Unit = {},
    openDetail: (String) -> Unit = {},
    vaultListState: RealVaultListState,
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
            canEdit = openEntry.keyFingerprint == null || snapshot.keys.any { it.fingerprint == openEntry.keyFingerprint },
            onSave = { controller.save(it) },
            iconImages = snapshot.iconImages,
            notify = notify,
        )
    } else if (showRealVault && detailEntryId != null) {
        PageBody {
            InfoCard("Este elemento ya no está disponible. Puede haber cambiado tras una sincronización.")
            PrimaryButton("Volver a la bóveda", onClick = closeDetail)
        }
    } else if (showRealVault) {
        RealVaultList(
            snapshot.entries, snapshot.unsupportedEntryCount, snapshot.busy, snapshot.error,
            onOpen = { openDetail(it.id) },
            onCreate = { chooseKind = true },
            iconImages = snapshot.iconImages,
            listState = vaultListState,
        )
    } else if (keyOnly && !manualImport && snapshot.key != null) {
        RealKeyList(snapshot.key!!, notify = notify, openDevices = openDevices)
    } else PageBody {
        if (!snapshot.ready && snapshot.error == null) CircularProgressIndicator()
        // Import-file failures must remain visible even when another identity is already stored.
        // Passphrase errors stay beside the secure field in its dialog.
        val pageError = snapshot.error.takeIf { !unlockDialog && !importing && (snapshot.key == null || manualImport) }
        pageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (pageError != null) {
            TextButton(onClick = { controller.refresh() }, enabled = !snapshot.busy) { Text("Volver a cargar") }
        }
        val key = snapshot.key
        if ((key == null || manualImport) && snapshot.ready) {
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
                        message = "Recibe tu clave desde un Desktop vinculado o impórtala desde un archivo.",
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
                        title = "Prepara tu bóveda",
                        message = "Vincula tu Desktop para recibir tu clave OpenPGP y sincronizar tus elementos. Si ya tienes un archivo de clave privada, también puedes importarlo.",
                        action = "Vincular con Desktop", enabled = !snapshot.busy,
                        onAction = openDevices,
                    )
                    ActionRow(
                        title = "Importar clave desde archivo",
                        subtitle = "Usa una clave privada OpenPGP protegida con contraseña",
                        onClick = openManualImport,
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
        enabledKinds = setOf(
            EntryKind.LOGIN, EntryKind.NOTE, EntryKind.CARD, EntryKind.TOTP,
            EntryKind.IDENTITY, EntryKind.WIFI, EntryKind.LICENSE, EntryKind.CUSTOM,
        ),
        onSelectKind = { kind ->
            val localKind = when (kind) {
                EntryKind.LOGIN -> LocalEntryKind.LOGIN
                EntryKind.NOTE -> LocalEntryKind.NOTE
                EntryKind.CARD -> LocalEntryKind.CARD
                EntryKind.TOTP -> LocalEntryKind.TOTP
                EntryKind.IDENTITY -> LocalEntryKind.IDENTITY
                EntryKind.WIFI -> LocalEntryKind.WIFI
                EntryKind.LICENSE -> LocalEntryKind.LICENSE
                EntryKind.SSH -> LocalEntryKind.SSH_KEY
                EntryKind.CUSTOM -> LocalEntryKind.CUSTOM
            }
            if (!snapshot.busy) {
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
        RealEntryEditor(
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
