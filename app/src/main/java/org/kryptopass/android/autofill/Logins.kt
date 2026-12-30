package org.kryptopass.android.autofill

import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.autofill.Asker
import org.kryptopass.autofill.Closeness
import org.kryptopass.autofill.Page
import org.kryptopass.vault.Identifier
import org.kryptopass.vault.ValueKind
import org.kryptopass.vault.VaultAnswer
import org.kryptopass.vault.VaultContent
import org.kryptopass.vault.VaultEntry
import org.kryptopass.vault.VaultRepository

/** @param address the saved one, when the person has to see it before choosing. */
internal class Fitting(val entry: VaultEntry, val exact: Boolean, val address: String?)

internal val VaultEntry.user: String? get() = (identifier as? Identifier.Text)?.value
internal val VaultEntry.name: String get() = title.ifBlank { textOf(R.string.app_unnamed) }
/** Where it is for, to say it to the person. */
internal val VaultEntry.place: String? get() = origins.firstNotNullOfOrNull(::place)
private fun place(origin: String) = Page.savedAddress(origin) ?: origin.substringAfter("androidapp://", "").trimEnd('/').ifEmpty { null }

/** The accounts that can be filled in. */
internal fun VaultContent.logins(): List<VaultEntry> = entries.filter { it.template == "login" && !it.trashed && it.unreadable == null }.sortedBy { it.title.lowercase() }

/** Those of [asker], the surest first. */
internal fun List<VaultEntry>.fitting(asker: Asker): List<Fitting> = mapNotNull { entry ->
    asker.match(entry.origins)?.let { found -> Fitting(entry, found.closeness == Closeness.Exact, if (found.closeness == Closeness.Exact) null else place(found.address)) }
}.sortedWith(compareBy({ !it.exact }, { !it.entry.favorite }))

/** What goes in each field, only for the ones that the form has. */
internal class Values(val user: String?, val password: String?, val code: String?) {
    val isEmpty get() = user.isNullOrEmpty() && password.isNullOrEmpty() && code.isNullOrEmpty()
    override fun toString() = "Values(<redacted>)"
}

/** Reads the secrets of [entry], one by one and only if there is where to put them. */
internal suspend fun VaultRepository.values(entry: VaultEntry, user: Boolean, password: Boolean, code: Boolean): VaultAnswer<Values> {
    suspend fun read(wanted: Boolean, field: org.kryptopass.vault.FieldInfo?): VaultAnswer<String?> =
        if (!wanted || field == null) VaultAnswer.Done(null) else copyable(entry.id, field.name, field.index)
    val secret = entry.fields.firstOrNull { it.kind == ValueKind.Password } ?: entry.secret
    val found = listOf(read(user, entry.main), read(password, secret), read(code, entry.fields.firstOrNull { it.kind == ValueKind.Code })).map {
        when (it) {
            is VaultAnswer.Done -> it.value
            VaultAnswer.Cancelled -> return VaultAnswer.Cancelled
            is VaultAnswer.NoKey -> return it
            is VaultAnswer.Refused -> return it
        }
    }
    return VaultAnswer.Done(Values(found[0], found[1], found[2]))
}
