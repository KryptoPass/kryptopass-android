package org.kryptopass.connection

import android.content.Context
import java.io.File
import java.security.MessageDigest

private val DOMAIN = "org.kryptopass.device-trust.v1\u0000".toByteArray(Charsets.US_ASCII)

/** The name under which everything of this phone's pairings has always been kept: changing it would lose it all. */
internal const val PROFILE_NAME = "peers-v1"

/** Where the trust list has always been: changing this would unlink every phone. */
internal fun trustFile(context: Context): File {
    val digest = MessageDigest.getInstance("SHA-256").apply {
        update(DOMAIN)
        update(PROFILE_NAME.toByteArray(Charsets.US_ASCII))
    }.digest()
    val name = digest.joinToString(separator = "") { "%02x".format(it) }
    return File(File(context.noBackupFilesDir, "peers-v1"), "trust-$name.sqlite3")
}
