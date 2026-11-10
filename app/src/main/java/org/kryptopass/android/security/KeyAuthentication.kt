package org.kryptopass.android.security

import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.crypto.Cipher
import kotlin.coroutines.resume

/** One operation-bound biometric prompt shared by local unlock, configuration and PC approvals. */
suspend fun authenticateKey(
    activity: FragmentActivity?,
    crypto: BiometricPrompt.CryptoObject,
    title: String,
): Cipher? {
    if (activity == null) return null
    return suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (continuation.isActive) continuation.resume(result.cryptoObject?.cipher)
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (continuation.isActive) continuation.resume(null)
            }
        })
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(title)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG).setNegativeButtonText("Cancelar").build()
        try { prompt.authenticate(info, crypto) }
        catch (_: Exception) { if (continuation.isActive) continuation.resume(null) }
    }
}
