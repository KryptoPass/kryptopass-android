package org.kryptopass.android.services

import org.kryptopass.android.R
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.R as Screens
import org.kryptopass.screens.api.Outcome
import org.kryptopass.template.Issue
import org.kryptopass.vault.EntryValue
import org.kryptopass.vault.FieldInfo
import org.kryptopass.vault.Identifier
import org.kryptopass.vault.Problem
import org.kryptopass.vault.Refusal
import org.kryptopass.vault.StateField
import org.kryptopass.vault.Unreadable
import org.kryptopass.vault.ValueKind
import org.kryptopass.vault.VaultAnswer
import org.kryptopass.vault.Weakness

// What :kp-vault says, as the person reads it.

/** One and several. The templates have no plural, and the ones that come first when creating are those of every day. */
internal val KINDS = linkedMapOf(
    "login" to (R.string.app_kind_login to R.string.app_kinds_login),
    "note" to (R.string.app_kind_note to R.string.app_kinds_note),
    "card" to (R.string.app_kind_card to R.string.app_kinds_card),
    "passport" to (R.string.app_kind_passport to R.string.app_kinds_passport),
    "wifi" to (R.string.app_kind_wifi to R.string.app_kinds_wifi),
    "totp" to (R.string.app_kind_totp to R.string.app_kinds_totp),
    "password" to (R.string.app_kind_password to R.string.app_kinds_password),
    "server" to (R.string.app_kind_server to R.string.app_kinds_server),
    "ssh-key" to (R.string.app_kind_ssh_key to R.string.app_kinds_ssh_key),
    "license" to (R.string.app_kind_license to R.string.app_kinds_license),
    "identity" to (R.string.app_kind_identity to R.string.app_kinds_identity),
    "bank-account" to (R.string.app_kind_bank_account to R.string.app_kinds_bank_account),
    "email-account" to (R.string.app_kind_email_account to R.string.app_kinds_email_account),
    "drivers-license" to (R.string.app_kind_drivers_license to R.string.app_kinds_drivers_license),
    "membership" to (R.string.app_kind_membership to R.string.app_kinds_membership),
    "database" to (R.string.app_kind_database to R.string.app_kinds_database),
    "api-token" to (R.string.app_kind_api_token to R.string.app_kinds_api_token),
    "crypto-wallet" to (R.string.app_kind_crypto_wallet to R.string.app_kinds_crypto_wallet),
    "custom" to (R.string.app_kind_custom to R.string.app_kinds_custom),
)
internal val USUAL = KINDS.keys.take(6).toSet()

internal fun <T> VaultAnswer<T>.outcome(): Outcome<T> = when (this) {
    is VaultAnswer.Done -> Outcome.Done(value)
    VaultAnswer.Cancelled -> Outcome.Cancelled
    is VaultAnswer.NoKey -> answer.outcome()
    is VaultAnswer.Refused -> Outcome.Failed(reason.words)
}

internal val Refusal.words get() = when (this) {
    Refusal.CLOSED -> textOf(R.string.app_vault_closed)
    Refusal.GONE -> textOf(R.string.app_item_gone)
    Refusal.CHANGED -> textOf(R.string.app_item_changed)
    Refusal.PARTED -> textOf(R.string.app_item_parted)
    Refusal.UNREADABLE -> textOf(R.string.app_item_unreadable)
    Refusal.MISSING_KEY -> textOf(R.string.app_item_missing_key)
    Refusal.UNKNOWN_FOLDER -> textOf(R.string.app_folder_gone)
    Refusal.FOLDER_NAME -> textOf(R.string.app_folder_name)
    Refusal.FOLDER_CIRCLE -> textOf(R.string.app_folder_circle)
    Refusal.CANNOT_JOIN -> textOf(R.string.app_item_cannot_join)
    Refusal.INVALID -> textOf(R.string.app_item_invalid)
    Refusal.TOO_LARGE -> textOf(R.string.app_too_large)
    Refusal.NOT_A_BACKUP -> textOf(R.string.app_not_a_backup)
    Refusal.FOREIGN_BACKUP -> textOf(R.string.app_backup_foreign)
    Refusal.DAMAGED_BACKUP -> textOf(R.string.app_backup_damaged)
    Refusal.UNSUPPORTED_BACKUP -> textOf(R.string.app_backup_unsupported)
    Refusal.STORAGE -> textOf(R.string.app_vault_not_read)
    Refusal.FAILED -> textOf(R.string.app_something)
}

internal val Problem.words get() = when (code) {
    Issue.REQUIRED -> textOf(R.string.app_field_required)
    Issue.TOO_LONG -> textOf(R.string.app_field_too_long)
    Issue.TOO_MANY -> (limit ?: 0).let { Texts.plural(R.plurals.app_field_too_many, it, it) }
    Issue.INVALID_URL -> textOf(R.string.app_field_url)
    Issue.INVALID_EMAIL -> textOf(R.string.app_field_email)
    Issue.INVALID_PHONE -> textOf(R.string.app_field_phone)
    Issue.INVALID_NUMBER -> textOf(R.string.app_field_number)
    Issue.INVALID_DATE -> textOf(R.string.app_field_date)
    Issue.INVALID_TOTP -> textOf(R.string.app_field_totp)
    Issue.INVALID_CARD_NUMBER -> textOf(R.string.app_field_card_number)
    Issue.INVALID_DIGITS -> textOf(R.string.app_field_digits)
    Issue.INVALID_CHARACTERS -> textOf(R.string.app_field_characters)
    Issue.INVALID_SSH_KEY -> textOf(R.string.app_field_ssh_key)
    Issue.INVALID_WIFI_PASSWORD -> textOf(R.string.app_field_wifi_password)
    else -> textOf(R.string.app_field_not_fit)
}

internal val Weakness.words: String get() {
    val twice = when (repeated.size) {
        0 -> null
        1 -> textOf(R.string.app_password_repeated, repeated[0])
        else -> (repeated.size - 1).let { Texts.plural(R.plurals.app_password_repeated_more, it, repeated[0], it) }
    }
    return if (!short) twice.orEmpty() else if (twice == null) textOf(R.string.app_password_short) else textOf(R.string.app_password_both, twice)
}

internal val Identifier.words get() = when (this) {
    is Identifier.Text -> value
    is Identifier.CardEnd -> textOf(R.string.app_card_end, digits)
}

/** The name in the list of what cannot even say what it is called, and why. */
internal val Unreadable.words: Pair<String, String> get() = when (this) {
    is Unreadable.Locked -> textOf(R.string.app_locked_item) to owners.filter { it.isNotEmpty() }.let { if (it.isEmpty()) textOf(R.string.app_locked_item_text) else textOf(R.string.app_locked_item_of, it.reduce { some, one -> textOf(R.string.app_or, some, one) }) }
    Unreadable.Foreign -> textOf(R.string.app_foreign_item) to textOf(R.string.app_foreign_item_text)
    Unreadable.Damaged -> textOf(R.string.app_damaged_item) to textOf(R.string.app_damaged_item_text)
}

internal val FieldInfo.words get() = label ?: when (name) {
    StateField.TITLE -> textOf(Screens.string.ui_name)
    StateField.FOLDER -> textOf(Screens.string.ui_folder)
    StateField.FAVORITE -> textOf(R.string.app_favorite)
    StateField.ICON -> textOf(R.string.app_icon)
    else -> name
}

/** What a field holds, or that it has nothing. */
internal fun FieldInfo.shown(text: String?): String = when {
    kind == ValueKind.Switch -> textOf(if (text == "true") R.string.app_yes else R.string.app_no)
    // An image has no name of its own.
    name == StateField.ICON -> textOf(if (text == null) R.string.app_automatic else R.string.app_chosen_image)
    text != null -> text
    name == StateField.FOLDER -> textOf(Screens.string.ui_none)
    else -> textOf(Screens.string.ui_empty)
}

internal val EntryValue.shown get() = if (field.kind.secret) null else field.shown(text)
