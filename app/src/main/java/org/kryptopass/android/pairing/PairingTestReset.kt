package org.kryptopass.android.pairing

import android.content.Context
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult

/** Strictly scoped destructive reset for instrumented tests only; never called from Activity. */
object PairingTestReset {
    fun reset(context: Context, suffix: String = "default"): Boolean {
        if (!org.kryptopass.android.BuildConfig.DEBUG ||
            suffix.isEmpty() || suffix.length > 48 || suffix.any { it !in 'a'..'z' && it !in '0'..'9' && it != '-' }
        ) {
            return false
        }
        val profile = when (val parsed = ProfileId.parse(PairingIdentityStore.TEST_PROFILE_PREFIX + suffix)) {
            is SecurityResult.Success -> parsed.value
            is SecurityResult.Failure -> return false
        }
        if (!RecoveryMetadataStore(context, profile.value).clear()) return false
        val store = PairingIdentityStore(context)
        val identityResult = store.resetInstrumentedTestProfile(profile)
        val trustReset = TrustRepository.resetInstrumentedTest(context, profile)
        return identityResult is SecurityResult.Success && trustReset
    }
}
