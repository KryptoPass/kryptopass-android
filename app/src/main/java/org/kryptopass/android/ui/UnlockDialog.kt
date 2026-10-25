package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val MAX_PASSPHRASE_CHARS = 1024

/**
 * Unlock or import prompt styled like the app's cards. The passphrase lives only in a
 * secure field state and leaves it as a CharArray that the caller must wipe.
 */
@Composable
fun UnlockPassphraseDialog(
    importing: Boolean,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    title: String? = null,
    confirmLabel: String? = null,
    onSubmit: (CharArray) -> Unit,
) {
    val extended = LocalKryptoColors.current
    val state = rememberTextFieldState()
    var visible by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // The field never outlives the dialog, even if the composition is abandoned.
    DisposableEffect(Unit) { onDispose { state.clearText() } }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun submit() {
        if (busy || state.text.isEmpty()) return
        val text = state.text
        val passphrase = CharArray(text.length) { text[it] }
        state.clearText()
        visible = false
        onSubmit(passphrase)
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = !busy),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = extended.cardBackground,
            border = BorderStroke(1.dp, extended.cardBorder),
        ) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    title ?: if (importing) "Importar identidad OpenPGP" else "Desbloquear bóveda",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    color = extended.textPrimary, textAlign = TextAlign.Center,
                )
                OutlinedSecureTextField(
                    state = state,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .semantics { contentType = ContentType.Password },
                    enabled = !busy,
                    label = { Text("Contraseña de la clave") },
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                    inputTransformation = InputTransformation.maxLength(MAX_PASSPHRASE_CHARS),
                    textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                    onKeyboardAction = KeyboardActionHandler { submit() },
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }, enabled = !busy) {
                            Icon(
                                if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (visible) "Ocultar contraseña" else "Mostrar contraseña",
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = extended.accent,
                        unfocusedBorderColor = extended.cardBorder,
                        focusedLabelColor = extended.accent,
                        cursorColor = extended.accent,
                        focusedTextColor = extended.textPrimary,
                        unfocusedTextColor = extended.textPrimary,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                    ),
                )
                Button(
                    onClick = ::submit,
                    enabled = !busy && state.text.isNotEmpty(),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = extended.accent, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(Icons.Outlined.Fingerprint, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(confirmLabel ?: if (importing) "Importar y proteger" else "Desbloquear", fontWeight = FontWeight.SemiBold)
                    }
                }
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancelar", color = extended.textSecondary)
                }
            }
        }
    }
}
