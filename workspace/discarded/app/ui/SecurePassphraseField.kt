package org.kryptopass.android.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Whether the system may treat passphrase fields as autofillable. The autofill picker turns it off:
 * a field announcing itself as a password there makes Android open a session on our own screen,
 * which cancels the pending fill of the app that asked for it.
 */
val LocalPassphraseAutofillable = androidx.compose.runtime.staticCompositionLocalOf { true }

/** Shared password input for unlocking and importing an OpenPGP identity. */
@Composable
internal fun SecurePassphraseField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = "Contraseña de la clave",
    error: String? = null,
    onSubmit: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    val autofillable = LocalPassphraseAutofillable.current
    var visible by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state.text.isEmpty()) {
        if (state.text.isEmpty()) visible = false
    }
    OutlinedSecureTextField(
        state = state,
        modifier = if (autofillable) modifier.fillMaxWidth().semantics { contentType = ContentType.Password } else modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        inputTransformation = InputTransformation.maxLength(1024),
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        onKeyboardAction = KeyboardActionHandler { onSubmit() },
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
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
}
