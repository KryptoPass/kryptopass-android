package org.kryptopass.keystore

/** What works with the inside of a key. Only kp-openpgp uses it from outside this module; the rest ask kp-openpgp. */
@RequiresOptIn("Only kp-openpgp works with the inside of a key: ask it for the operation.")
@Retention(AnnotationRetention.BINARY)
annotation class KeyMaterial
