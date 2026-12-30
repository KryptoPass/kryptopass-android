package org.kryptopass.android.platform

import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.util.Log
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.kryptopass.keystore.FingerAnswer
import org.kryptopass.screens.R as Screens

/** The prompt of Android. It goes away if whoever asked is cancelled. */
internal object Finger {
    /** With a finger only, and [cipher] works after it. */
    suspend fun allow(title: String, subtitle: String?, cipher: Cipher): FingerAnswer = when (val said = show(title, subtitle, cipher)) {
        is Said.No -> FingerAnswer.Refused(said.code, said.message)
        is Said.Yes -> said.cipher?.let { FingerAnswer.Accepted(it) } ?: FingerAnswer.Refused(BiometricPrompt.BIOMETRIC_ERROR_UNABLE_TO_PROCESS, "")
    }

    sealed interface Said {
        class Yes(val cipher: Cipher?) : Said
        class No(val code: Int, val message: CharSequence) : Said
    }

    /** @param cipher null also accepts the PIN of the phone. */
    suspend fun show(title: String, subtitle: String?, cipher: Cipher?): Said = withContext(Dispatchers.Main) {
        val activity = Windows.front.value ?: return@withContext Said.No(BiometricPrompt.BIOMETRIC_ERROR_CANCELED, "")
        suspendCancellableCoroutine<Said> { waiting ->
            val stop = CancellationSignal()
            fun answer(said: Said) { if (waiting.isActive) waiting.resume(said) }
            val prompt = BiometricPrompt.Builder(activity as Context).setTitle(title).setConfirmationRequired(false).apply {
                if (subtitle != null) setSubtitle(subtitle)
                if (cipher == null) setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
                else setAllowedAuthenticators(BIOMETRIC_STRONG).setNegativeButton(textOf(Screens.string.ui_cancel), activity.mainExecutor) { _, _ -> answer(Said.No(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "")) }
            }.build()
            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(Said.Yes(result.cryptoObject?.cipher))
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    Log.i("KryptoPassFinger", "Prompt ended code=$code")
                    answer(Said.No(code, message))
                }
            }
            waiting.invokeOnCancellation { stop.cancel() }
            if (cipher == null) prompt.authenticate(stop, activity.mainExecutor, callback)
            else prompt.authenticate(BiometricPrompt.CryptoObject(cipher), stop, activity.mainExecutor, callback)
        }
    }
}
