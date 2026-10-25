package org.kryptopass.android.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.crypto.Cipher
import kotlin.coroutines.resume

@Composable
fun SyntheticKeyImportScreen(
    transferId: String,
    snapshot: SyntheticKeyTransferSnapshot?,
    backend: DeviceBackendBridge?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.fragmentActivity() }
    val passphrase = remember(transferId) { TextFieldState() }
    var localError by remember(transferId) { mutableStateOf<String?>(null) }
    val current = snapshot?.takeIf { it.transferId == transferId }
    val phase = current?.phase
    val busy = phase == SyntheticKeyTransferPhase.IMPORTING
    val vaultIdentity = current?.vaultIdentity == true
    val owner = LocalLifecycleOwner.current

    LaunchedEffect(passphrase.text) { localError = null }

    DisposableEffect(owner, passphrase) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) passphrase.clearText()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(backend, transferId) {
        onDispose {
            passphrase.clearText()
            backend?.cancelSyntheticKeyTransfer(transferId)
        }
    }

    fun submit() {
        if (phase != SyntheticKeyTransferPhase.IMPORT_READY || backend == null) return
        val text = passphrase.text
        if (text.isEmpty()) {
            localError = "Escribe la contraseña de la clave."
            return
        }
        val characters = CharArray(text.length) { text[it] }
        passphrase.clearText()
        localError = null
        // Logs only that a passphrase was entered, never its value or length.
        android.util.Log.i("KryptoPassKeyTransfer", "Import UI: passphrase entered, starting import")
        backend.importSyntheticKeyTransfer(
            transferId,
            characters,
            { crypto -> authenticateSyntheticKey(activity, crypto) },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (vaultIdentity) {
            Text(
                "Tu clave OpenPGP desde Desktop. Comprueba que el fingerprint es el mismo que muestra Desktop.",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Solo clave sintética de prueba. Nunca uses esta transferencia con secretos reales.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Text("Desktop: ${current?.senderLabel.orEmpty()}", style = MaterialTheme.typography.titleMedium)
        Text("Fingerprint OpenPGP", style = MaterialTheme.typography.labelLarge)
        Text(current?.fingerprint.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        Text("Tamaño: ${current?.totalSize ?: 0} bytes", style = MaterialTheme.typography.bodyMedium)

        when (phase) {
            SyntheticKeyTransferPhase.IMPORT_READY, SyntheticKeyTransferPhase.IMPORTING -> {
                Text(
                    if (vaultIdentity) {
                        "La clave se recibió completa. Escribe su contraseña de GnuPG para comprobarla y guardarla protegida con tu biometría."
                    } else {
                        "La clave de prueba se recibió completa. Escribe su contraseña local para guardarla en el almacén biométrico aislado."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                SecurePassphraseField(
                    state = passphrase,
                    modifier = Modifier.fillMaxWidth(),
                    label = if (vaultIdentity) "Contraseña de la clave" else "Contraseña sintética",
                    enabled = !busy,
                    error = localError,
                    onSubmit = ::submit,
                )
                current?.message?.let { message ->
                    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    enabled = phase == SyntheticKeyTransferPhase.IMPORT_READY && passphrase.text.isNotEmpty() && backend != null,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = ::submit,
                ) {
                    androidx.compose.material3.Icon(Icons.Outlined.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Proteger con biometría")
                }
            }
            SyntheticKeyTransferPhase.COMPLETE -> {
                Text(
                    current?.message ?: "La clave quedó protegida y se envió el comprobante a Desktop.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    if (vaultIdentity) "La clave quedó guardada y protegida en este teléfono."
                    else "La identidad se guardó en el almacén aislado de pruebas.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Listo") }
            }
            SyntheticKeyTransferPhase.UNCERTAIN -> {
                Text(current?.message ?: "La clave se guardó; no se sabe si Desktop recibió el comprobante.")
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Cerrar") }
            }
            SyntheticKeyTransferPhase.FAILED, SyntheticKeyTransferPhase.REJECTED -> {
                Text(current?.message ?: "La transferencia se cerró sin guardar la clave.")
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Cerrar") }
            }
            SyntheticKeyTransferPhase.RECEIVING -> {
                Text(
                    if (vaultIdentity) "Recibiendo tu clave de Desktop…" else "Recibiendo la clave sintética de Desktop…",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            SyntheticKeyTransferPhase.OFFERED -> {
                Text(
                    if (vaultIdentity) "Oferta aceptada. Esperando el envío de tu clave…"
                    else "Oferta aceptada. Esperando el envío de la clave sintética…",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            null -> {
                Text("Esta transferencia ya no está activa.", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Cerrar") }
            }
        }

        if (phase !in setOf(SyntheticKeyTransferPhase.COMPLETE, SyntheticKeyTransferPhase.FAILED,
                SyntheticKeyTransferPhase.REJECTED, SyntheticKeyTransferPhase.UNCERTAIN)
        ) {
            TextButton(
                onClick = {
                    android.util.Log.i("KryptoPassKeyTransfer", "Import UI: user cancelled transfer phase=$phase")
                    passphrase.clearText()
                    backend?.cancelSyntheticKeyTransfer(transferId)
                    onDone()
                },
            ) { Text("Cancelar transferencia") }
        }
    }
}

private suspend fun authenticateSyntheticKey(
    activity: FragmentActivity?,
    crypto: BiometricPrompt.CryptoObject,
): Cipher? {
    if (activity == null) {
        android.util.Log.w("KryptoPassKeyTransfer", "Biometric unavailable: no FragmentActivity")
        return null
    }
    return suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    android.util.Log.i("KryptoPassKeyTransfer", "Biometric succeeded cipher=${result.cryptoObject?.cipher != null}")
                    if (continuation.isActive) continuation.resume(result.cryptoObject?.cipher)
                }

                override fun onAuthenticationFailed() {
                    android.util.Log.i("KryptoPassKeyTransfer", "Biometric not recognized, prompt stays open")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    android.util.Log.w("KryptoPassKeyTransfer", "Biometric error code=$errorCode")
                    if (continuation.isActive) continuation.resume(null)
                }
            },
        )
        continuation.invokeOnCancellation {
            android.util.Log.w("KryptoPassKeyTransfer", "Biometric prompt cancelled by caller")
            prompt.cancelAuthentication()
        }
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Proteger clave sintética")
            .setSubtitle("Confirma el acceso al almacén de pruebas")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancelar")
            .build()
        try {
            android.util.Log.i("KryptoPassKeyTransfer", "Biometric prompt shown")
            prompt.authenticate(promptInfo, crypto)
        } catch (error: Exception) {
            android.util.Log.w("KryptoPassKeyTransfer", "Biometric prompt could not start", error)
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
