package org.kryptopass.android.autofill

import java.net.URI
import java.util.Locale
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry

/**
 * Which login entries belong to the app or site asking to be filled. A match only orders the
 * list: the person always picks the entry, so a wrong claim never fills anything by itself.
 */
object AutofillMatching {
    /** Scheme Desktop and other password managers use to tie a login to an Android app. */
    const val ANDROID_APP_SCHEME = "androidapp://"

    /** Logins that can fill a form: not in the trash, readable and with something to fill. */
    fun candidates(entries: List<LocalVaultEntry>): List<LocalVaultEntry> = entries.filter {
        it.kind == LocalEntryKind.LOGIN && !it.trashed && !it.isTombstone && it.unavailableReason == null &&
            (it.username.isNotEmpty() || it.password.isNotEmpty())
    }

    fun matches(entry: LocalVaultEntry, packageName: String, webDomain: String?): Boolean =
        entry.urls.any { url -> matchesUrl(url, packageName, webDomain) }

    private fun matchesUrl(url: String, packageName: String, webDomain: String?): Boolean {
        val value = url.trim()
        if (value.startsWith(ANDROID_APP_SCHEME, ignoreCase = true)) {
            return value.substring(ANDROID_APP_SCHEME.length).trimEnd('/').equals(packageName, ignoreCase = true)
        }
        val domain = webDomain ?: return false
        val host = hostOf(value) ?: return false
        return sameSite(host, domain)
    }

    /** Host of a stored URL; a bare `example.com` counts as https. */
    fun hostOf(url: String): String? {
        val text = url.trim().takeIf { it.isNotEmpty() } ?: return null
        val withScheme = if ("://" in text) text else "https://$text"
        val uri = try { URI(withScheme) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        return uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
    }

    /** `accounts.example.com` fills with an entry for `example.com`, and the other way round. */
    private fun sameSite(entryHost: String, formDomain: String): Boolean {
        val form = formDomain.removePrefix("www.")
        return form == entryHost || form.endsWith(".$entryHost") || entryHost.endsWith(".$form")
    }
}
