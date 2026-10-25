package org.kryptopass.android.security

import android.content.Context
import android.os.Build

enum class CapabilityReadiness {
    DEVICE_CHECK_REQUIRED,
    NOT_IMPLEMENTED,
    UNAVAILABLE,
}

data class AndroidSecurityCapabilities(
    val encryptedProfileStorage: CapabilityReadiness,
    val deviceIdentity: CapabilityReadiness,
    val trustedPeers: CapabilityReadiness,
    val gpg: CapabilityReadiness,
)

/**
 * Lazy Android security dependencies. Construction creates no profile, file, key, or identity;
 * Keystore and no-backup storage are only touched when an explicit store operation is called.
 */
class AndroidSecurityGraph(context: Context) {
    private val applicationContext = context.applicationContext

    val capabilities = AndroidSecurityCapabilities(
        encryptedProfileStorage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            CapabilityReadiness.DEVICE_CHECK_REQUIRED
        } else {
            CapabilityReadiness.UNAVAILABLE
        },
        deviceIdentity = CapabilityReadiness.NOT_IMPLEMENTED,
        trustedPeers = CapabilityReadiness.NOT_IMPLEMENTED,
        gpg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            CapabilityReadiness.DEVICE_CHECK_REQUIRED
        } else {
            CapabilityReadiness.UNAVAILABLE
        },
    )

    val encryptedProfileStore: EncryptedProfileStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EncryptedProfileStore(
            records = AndroidAtomicFileProfileRecords(applicationContext),
            keyProvider = AndroidKeystoreAeadKeyProvider(),
        )
    }
}
