package org.kryptopass.android.vault

import android.content.Context

/**
 * The key that encrypts NEW entries. It is a plain preference: it never decides which records
 * Sync exchanges and it is not a secret, so it lives outside the sealed keyring.
 */
object DefaultKeyPreference {
    private const val FILE = "kryptopass_default_key"
    private const val KEY = "defaultKeyFingerprint"

    /** The saved choice when [held] still contains it, otherwise the first held identity. */
    fun resolve(context: Context, held: List<String>): String? {
        if (held.isEmpty()) return null
        val saved = try {
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        } catch (_: Exception) { null }
        return saved?.takeIf { it in held } ?: held.first()
    }

    /** Persists [fingerprint] synchronously so a following Sync session already sees it. */
    fun save(context: Context, fingerprint: String): Boolean = try {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY, fingerprint).commit()
    } catch (_: Exception) { false }
}
