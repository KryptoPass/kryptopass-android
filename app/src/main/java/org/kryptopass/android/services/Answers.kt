package org.kryptopass.android.services

import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.Reply
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.openpgp.KeyringError
import org.kryptopass.openpgp.KeyringException
import org.kryptopass.screens.api.Outcome

/** What :kp-keystore and :kp-openpgp answer, as the person reads it. */
internal fun <T> KeyAnswer<T>.outcome(): Outcome<T> = when (this) {
    is KeyAnswer.Done -> Outcome.Done(value)
    KeyAnswer.Cancelled, KeyAnswer.Locked -> Outcome.Cancelled
    KeyAnswer.NeedsPerson -> Outcome.Failed(textOf(R.string.app_open_to_go_on))
    KeyAnswer.WrongPassword -> Outcome.Failed(textOf(R.string.app_wrong_password))
    is KeyAnswer.Refused -> Outcome.Failed(message.toString().ifBlank { textOf(R.string.app_finger_failed) })
    KeyAnswer.NoFinger -> Outcome.Failed(textOf(R.string.app_finger_none))
    is KeyAnswer.NotRemembered -> Outcome.Failed(textOf(R.string.app_finger_no_longer))
    KeyAnswer.OnlyFinger -> Outcome.Failed(textOf(R.string.app_finger_only))
    KeyAnswer.Lost -> Outcome.Failed(textOf(R.string.app_finger_lost))
    is KeyAnswer.Failed -> Outcome.Failed(cause.reason())
}

/** The same for :kp-connection, which brings its own texts. */
internal fun <T> Reply<T>.outcome(): Outcome<T> = when (this) {
    is Reply.Done -> Outcome.Done(value)
    is Reply.Failed -> Outcome.Failed(name.let { if (it == null) textOf(text) else textOf(text, it) })
    is Reply.Key -> answer.outcome()
}

/** Also for what throws because it asks nobody, such as reading a certificate. */
internal fun Throwable.reason(): String = when {
    this is OpenPgpException -> when (code) {
        OpenPgpErrorCode.PUBLIC_KEY_ONLY -> textOf(R.string.app_key_public_only)
        OpenPgpErrorCode.MULTIPLE_KEYS -> textOf(R.string.app_key_several)
        OpenPgpErrorCode.UNSUPPORTED_KEY, OpenPgpErrorCode.UNSUPPORTED_ALGORITHM -> textOf(R.string.app_key_unsupported)
        OpenPgpErrorCode.MALFORMED_KEY, OpenPgpErrorCode.INVALID_INPUT, OpenPgpErrorCode.INPUT_TOO_LARGE -> textOf(R.string.app_not_a_key)
        OpenPgpErrorCode.WRONG_PASSPHRASE -> textOf(R.string.app_wrong_password)
        else -> SOMETHING
    }
    this is KeyringException -> when (error) {
        is KeyringError.InvalidInput -> textOf(R.string.app_key_check_who)
        KeyringError.MalformedKey -> textOf(R.string.app_not_a_key)
        KeyringError.NoSecretMaterial -> textOf(R.string.app_key_public_only)
        KeyringError.WrongPassphrase -> textOf(R.string.app_wrong_password)
        else -> SOMETHING
    }
    this is IllegalStateException && message == "key_already_kept" -> textOf(R.string.app_key_already)
    this is IllegalStateException && message == "finger_not_in_hardware" -> textOf(R.string.app_finger_weak)
    else -> SOMETHING
}

private val SOMETHING get() = textOf(R.string.app_something)
