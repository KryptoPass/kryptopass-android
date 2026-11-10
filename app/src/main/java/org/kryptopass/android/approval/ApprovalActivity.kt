package org.kryptopass.android.approval

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.CharBuffer
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.kryptopass.android.ui.AppearancePreferences
import org.kryptopass.android.ui.ButtonKind
import org.kryptopass.android.ui.InlineMessage
import org.kryptopass.android.ui.KdeTheme
import org.kryptopass.android.ui.KryptoButton
import org.kryptopass.android.ui.KryptoCard
import org.kryptopass.android.ui.LocalKryptoColors
import org.kryptopass.android.ui.MessageKind
import org.kryptopass.android.ui.PageBody
import org.kryptopass.android.ui.SectionTitle
import org.kryptopass.android.ui.SecurePassphraseField

/**
 * Answers one approval request of a linked computer. It never opens the vault: confirming takes
 * device authentication, a passphrase is typed here or read from [ApprovalPassphraseStore] after
 * biometrics. When the request expires, is withdrawn or its session ends the screen closes and
 * nothing is sent.
 */
class ApprovalActivity : AppCompatActivity() {
    private var requestedId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Always protected, whatever the screenshot preference says: a passphrase is typed here,
        // and an overlay must not be able to pass a touch through to "Permitir" or "Enviar".
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        requestedId = intent.getStringExtra(EXTRA_ID)
        Log.i(TAG, "Approval: screen opened id=${requestedId?.take(8)}")
        setContent {
            KdeTheme(this, AppearancePreferences.theme(this), AppearancePreferences.dynamicColors(this)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        ApprovalHost(
                            activity = this@ApprovalActivity,
                            requestedId = requestedId,
                            onFinish = { finish() },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val next = intent.getStringExtra(EXTRA_ID) ?: return
        // A new request never replaces the one on screen while it is open (the person may be typing);
        // a tap on its notification does. The other ones follow when this one is answered.
        val shown = requestedId?.let(ApprovalCenter::view)
        if (shown == null || intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)) requestedId = next
    }

    override fun onDestroy() {
        Log.i(TAG, "Approval: screen closed")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KryptoPassApproval"
        private const val EXTRA_ID = "org.kryptopass.approval.ID"
        private const val EXTRA_FROM_NOTIFICATION = "org.kryptopass.approval.FROM_NOTIFICATION"

        fun intent(context: Context, idHex: String, fromNotification: Boolean = false): Intent =
            Intent(context, ApprovalActivity::class.java)
            .putExtra(EXTRA_ID, idHex)
            .putExtra(EXTRA_FROM_NOTIFICATION, fromNotification)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

@Composable
private fun ApprovalHost(activity: AppCompatActivity, requestedId: String?, onFinish: () -> Unit) {
    val requests by ApprovalCenter.requests.collectAsState()
    // The asked request, or the next open one; with none left the screen closes.
    val current = requests.firstOrNull { it.idHex == requestedId } ?: requests.firstOrNull()
    LaunchedEffect(current == null) {
        if (current == null) {
            Log.i("KryptoPassApproval", "Approval: no open request left, closing screen")
            onFinish()
        }
    }
    if (current != null) {
        // A fresh state per request: nothing typed for one request survives into another.
        androidx.compose.runtime.key(current.idHex) {
            ApprovalScreen(activity, current, pending = requests.size - 1)
        }
    }
}

@Composable
private fun ApprovalScreen(activity: AppCompatActivity, request: ApprovalView, pending: Int) {
    val colors = LocalKryptoColors.current
    val scope = rememberCoroutineScope()
    val store = remember { ApprovalPassphraseStore(activity.applicationContext) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(request.idHex) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    val secondsLeft = ((request.expiresAtElapsed - now + 999) / 1000).coerceAtLeast(0)

    fun answer(decision: Int, passphrase: ByteArray? = null): Boolean {
        val sent = ApprovalCenter.respond(request.idHex, decision, passphrase)
        if (!sent) message = "La petición ya no está abierta. No se envió nada."
        return sent
    }

    PageBody {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            androidx.compose.material3.Icon(Icons.Outlined.Computer, contentDescription = null, tint = colors.accent)
            Column(Modifier.weight(1f)) {
                Text(
                    request.computerName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                Text(
                    if (request.kind == ApprovalWire.KIND_PASSPHRASE) "Pide la contraseña de una clave" else "Pide tu aprobación",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (request.requester.isNotBlank()) Detail("Solicitado por", request.requester)
                if (request.keyInfo.isNotBlank()) Detail("Clave", request.keyInfo, monospace = true)
                Detail("Operación", request.description.ifBlank { "Sin descripción" })
                Text(
                    "Caduca en $secondsLeft s" + if (pending > 0) " · $pending más pendiente(s)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }
        message?.let { InlineMessage(it, kind = MessageKind.Warning) }
        if (request.kind == ApprovalWire.KIND_CONFIRM) {
            KryptoButton("Permitir", Icons.Outlined.Check, enabled = !busy, busy = busy, kind = ButtonKind.Primary) {
                busy = true
                scope.launch {
                    Log.i("KryptoPassApproval", "Approval: confirm stage=device_auth id=${request.idHex.take(8)}")
                    val ok = authenticateDevice(activity, request.computerName)
                    if (ok) {
                        answer(ApprovalWire.DECISION_APPROVED)
                    } else {
                        Log.i("KryptoPassApproval", "Approval: confirm not authenticated id=${request.idHex.take(8)}")
                        message = "No se confirmó tu identidad. Puedes volver a intentarlo."
                    }
                    busy = false
                }
            }
        } else {
            PassphraseAnswer(activity, request, store, busy, onBusy = { busy = it }, onMessage = { message = it }, answer = ::answer)
        }
        KryptoButton("Denegar", Icons.Outlined.Block, enabled = !busy, kind = ButtonKind.Danger) {
            answer(ApprovalWire.DECISION_DENIED)
        }
        Text(
            "Si no respondes, el equipo pedirá la confirmación en su propia pantalla.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun PassphraseAnswer(
    activity: AppCompatActivity,
    request: ApprovalView,
    store: ApprovalPassphraseStore,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    onMessage: (String?) -> Unit,
    answer: (Int, ByteArray?) -> Boolean,
) {
    val colors = LocalKryptoColors.current
    val scope = rememberCoroutineScope()
    // Only the passphrase of a real key (a keygrip) may be kept or read back: a prompt without
    // one is not tied to any key, so a stored answer could go to a different question.
    val keepable = remember(request.keyInfo) { ApprovalPassphraseStore.isKeygrip(request.keyInfo) }
    var stored by remember { mutableStateOf(keepable && store.has(request.deviceIdHex, request.keyInfo)) }
    var typing by remember { mutableStateOf(!stored) }
    var keep by remember { mutableStateOf(false) }
    // Not saveable: a passphrase never goes to saved instance state.
    val field = remember { TextFieldState() }
    DisposableEffect(Unit) { onDispose { field.clearText() } }
    val id = request.idHex.take(8)

    if (stored && !typing) {
        KryptoButton("Enviar contraseña guardada", Icons.Outlined.Key, enabled = !busy, busy = busy, kind = ButtonKind.Primary) {
            onBusy(true)
            scope.launch {
                Log.i("KryptoPassApproval", "Approval: stored passphrase stage=prepare id=$id")
                when (val prepared = withContext(Dispatchers.IO) { store.prepareOpen(request.deviceIdHex, request.keyInfo) }) {
                    is ApprovalPassphraseStore.Prepared.Ready -> {
                        val cipher = authenticateCipher(activity, prepared.cipher, "Enviar la contraseña a ${request.computerName}")
                        if (cipher == null) {
                            Log.i("KryptoPassApproval", "Approval: stored passphrase stage=biometric result=cancelled id=$id")
                            onMessage("No se confirmó tu identidad. Puedes volver a intentarlo.")
                        } else {
                            val passphrase = store.open(prepared, request.deviceIdHex, request.keyInfo)
                            if (passphrase == null || passphrase.isEmpty() || passphrase.size > ApprovalWire.MAX_PASSPHRASE_BYTES) {
                                passphrase?.fill(0)
                                onMessage("No se pudo leer la contraseña guardada. Escríbela.")
                                typing = true
                            } else {
                                try {
                                    answer(ApprovalWire.DECISION_PASSPHRASE, passphrase)
                                } finally {
                                    passphrase.fill(0)
                                }
                            }
                        }
                    }
                    ApprovalPassphraseStore.Prepared.Invalidated -> {
                        stored = false
                        typing = true
                        onMessage("Cambió la biometría de este teléfono y se borraron las contraseñas guardadas. Escríbela.")
                    }
                    ApprovalPassphraseStore.Prepared.Missing -> {
                        stored = false
                        typing = true
                        onMessage("No hay contraseña guardada para esta clave. Escríbela.")
                    }
                    ApprovalPassphraseStore.Prepared.Unavailable -> {
                        typing = true
                        onMessage("El almacén seguro no está disponible. Escribe la contraseña.")
                    }
                }
                onBusy(false)
            }
        }
        KryptoButton("Escribir la contraseña", Icons.Outlined.Key, enabled = !busy) { typing = true }
        return
    }

    fun submit() {
        if (busy || field.text.isEmpty()) return
        val text = field.text
        val chars = CharArray(text.length) { text[it] }
        field.clearText()
        val bytes = utf8(chars)
        chars.fill('\u0000')
        if (bytes.isEmpty() || bytes.size > ApprovalWire.MAX_PASSPHRASE_BYTES) {
            bytes.fill(0)
            onMessage("La contraseña debe tener entre 1 y 1024 bytes.")
            return
        }
        onBusy(true)
        if (!keep || !keepable) {
            try {
                answer(ApprovalWire.DECISION_PASSPHRASE, bytes)
            } finally {
                bytes.fill(0)
                onBusy(false)
            }
            return
        }
        // Kept first, then sent: sending closes this screen, which would cancel the biometric prompt.
        // Whatever happens with keeping it, the typed passphrase is still sent.
        val appContext = activity.applicationContext
        scope.launch {
            try {
                Log.i("KryptoPassApproval", "Approval: remember passphrase stage=prepare id=$id")
                val ok = when (val prepared = withContext(Dispatchers.IO) { store.prepareSeal() }) {
                    is ApprovalPassphraseStore.Prepared.Ready -> {
                        val cipher = authenticateCipher(activity, prepared.cipher, "Guardar la contraseña en este teléfono")
                        cipher != null && withContext(Dispatchers.IO) {
                            store.seal(cipher, request.deviceIdHex, request.keyInfo, bytes)
                        }
                    }
                    else -> false
                }
                Log.i("KryptoPassApproval", "Approval: remember passphrase stage=seal ok=$ok id=$id")
                val sent = answer(ApprovalWire.DECISION_PASSPHRASE, bytes)
                if (sent) {
                    android.widget.Toast.makeText(
                        appContext,
                        if (ok) "Contraseña enviada y guardada en este teléfono" else "Contraseña enviada, pero no se guardó",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } finally {
                bytes.fill(0)
                onBusy(false)
            }
        }
    }

    SecurePassphraseField(field, enabled = !busy, label = "Contraseña de la clave", onSubmit = ::submit)
    if (keepable) Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(keep, enabled = !busy, role = Role.Checkbox, onValueChange = { keep = it }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = keep, onCheckedChange = null, enabled = !busy)
        Column {
            Text("Recordar en este teléfono", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
            Text(
                "Se guarda cifrada y solo se usa tras tu huella. Puedes olvidarla desde el detalle del equipo.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
    }
    KryptoButton("Enviar contraseña", Icons.AutoMirrored.Outlined.Send, enabled = !busy, busy = busy, kind = ButtonKind.Primary, onClick = ::submit)
}

@Composable
private fun Detail(label: String, value: String, monospace: Boolean = false) {
    val colors = LocalKryptoColors.current
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
            fontFamily = if (monospace) FontFamily.Monospace else null,
        )
    }
}

/** UTF-8 bytes of [chars] without a String; intermediate buffers are wiped. */
private fun utf8(chars: CharArray): ByteArray {
    val buffer: ByteBuffer = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(chars))
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    if (buffer.hasArray()) buffer.array().fill(0)
    return bytes
}

/** Biometrics or the screen lock, no key involved: what "Permitir" needs. */
private suspend fun authenticateDevice(activity: AppCompatActivity, computer: String): Boolean =
    suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                Log.i("KryptoPassApproval", "Approval: device authentication succeeded type=${result.authenticationType}")
                if (continuation.isActive) continuation.resume(true)
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                Log.w("KryptoPassApproval", "Approval: device authentication error code=$errorCode")
                if (continuation.isActive) continuation.resume(false)
            }
        })
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
        // Before Android 11 the screen lock can only be combined with weak biometrics.
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
        } else {
            Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Permitir en $computer")
            .setSubtitle("Confirma que eres tú")
            .setAllowedAuthenticators(authenticators)
            .build()
        try {
            prompt.authenticate(info)
        } catch (failure: Exception) {
            Log.w("KryptoPassApproval", "Approval: device authentication could not start reason=${failure.javaClass.simpleName}")
            if (continuation.isActive) continuation.resume(false)
        }
    }

/** Strong biometrics bound to the Keystore cipher of the passphrase store. */
private suspend fun authenticateCipher(activity: AppCompatActivity, cipher: Cipher, title: String): Cipher? =
    suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                Log.i("KryptoPassApproval", "Approval: biometric succeeded cipher=${result.cryptoObject?.cipher != null}")
                if (continuation.isActive) continuation.resume(result.cryptoObject?.cipher)
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                Log.w("KryptoPassApproval", "Approval: biometric error code=$errorCode")
                if (continuation.isActive) continuation.resume(null)
            }
        })
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancelar")
            .build()
        try {
            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        } catch (failure: Exception) {
            Log.w("KryptoPassApproval", "Approval: biometric prompt could not start reason=${failure.javaClass.simpleName}")
            if (continuation.isActive) continuation.resume(null)
        }
    }
