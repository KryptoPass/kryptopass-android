package org.kryptopass.android.vault

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest

/** Loads the local, build-generated OpenPGP fixture used by instrumented vault tests. */
internal class SyntheticSyncFixture private constructor(
    val secretKey: ByteArray,
    val fingerprint: String,
    val sha256: String,
    val size: Int,
    val passphrase: CharArray,
) {
    fun clear() {
        secretKey.fill(0)
        passphrase.fill('\u0000')
    }

    companion object {
        private const val ASSET_DIRECTORY = "synthetic-sync-v1"
        private const val MANIFEST_ASSET = "$ASSET_DIRECTORY/fixture.json"
        private const val SECRET_KEY_ASSET = "$ASSET_DIRECTORY/secret-key.pgp"
        private const val FIXTURE_ID = "kp-synthetic-key-v1"
        private const val MAX_SECRET_KEY_BYTES = 16 * 1024

        fun load(context: Context): SyntheticSyncFixture {
            val manifest = context.assets.open(MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText())
            }
            check(manifest.getString("fixture_id") == FIXTURE_ID) {
                "unexpected synthetic OpenPGP fixture identity"
            }
            val fingerprint = manifest.getString("fingerprint")
            check(fingerprint.matches(Regex("(?:[0-9A-Fa-f]{40}|[0-9A-Fa-f]{64})"))) {
                "invalid synthetic OpenPGP fixture fingerprint"
            }
            val expectedSha256 = manifest.getString("sha256").lowercase()
            check(expectedSha256.matches(Regex("[0-9a-f]{64}"))) {
                "invalid synthetic OpenPGP fixture checksum"
            }
            val expectedSize = manifest.getInt("size")
            check(expectedSize in 1..MAX_SECRET_KEY_BYTES) {
                "invalid synthetic OpenPGP fixture size"
            }
            val secretKey = context.assets.open(SECRET_KEY_ASSET).use { it.readBytes() }
            var transferred = false
            try {
                check(secretKey.size == expectedSize) {
                    "synthetic OpenPGP fixture size does not match its manifest"
                }
                val actualSha256 = MessageDigest.getInstance("SHA-256")
                    .digest(secretKey)
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
                check(actualSha256 == expectedSha256) {
                    "synthetic OpenPGP fixture checksum does not match its manifest"
                }
                val result = SyntheticSyncFixture(
                    secretKey = secretKey,
                    fingerprint = fingerprint.uppercase(),
                    sha256 = expectedSha256,
                    size = expectedSize,
                    passphrase = manifest.getString("passphrase").toCharArray(),
                )
                transferred = true
                return result
            } finally {
                if (!transferred) secretKey.fill(0)
            }
        }
    }
}
