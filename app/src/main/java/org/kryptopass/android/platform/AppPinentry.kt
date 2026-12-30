package org.kryptopass.android.platform

import javax.crypto.Cipher
import org.kryptopass.android.R
import org.kryptopass.keystore.Ask
import org.kryptopass.keystore.FingerAnswer
import org.kryptopass.keystore.Need
import org.kryptopass.keystore.Pinentry
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.screens.R as Screens

/** Asks for the permission of a key in the window that is in front: it is good for any Activity with [Questions.Host]. */
internal class AppPinentry(private val openPgp: OpenPgp) : Pinentry {
    override suspend fun password(ask: Ask): CharArray? {
        val refused = ask.finger?.takeIf { it.message.isNotBlank() }?.let { textOf(R.string.app_finger_refused, it.message) }
        return Questions.password(ask.need.title, textOf(Screens.string.ui_key_password), ask.wrong, listOfNotNull(owner(ask), refused).joinToString("\n").ifEmpty { null })
    }

    override suspend fun finger(ask: Ask, cipher: Cipher): FingerAnswer = Finger.allow(ask.need.title, owner(ask), cipher)

    private val Need.title get() = when (this) {
        is Need.Read -> textOf(Screens.string.ui_open_vault)
        Need.Sign -> textOf(R.string.app_ask_sign)
        Need.Change -> textOf(R.string.app_ask_change)
        Need.Remember -> textOf(Screens.string.ui_open_with_finger)
        Need.Protect -> textOf(R.string.app_ask_keep)
    }

    private fun owner(ask: Ask) = ask.key?.let { key -> runCatching { openPgp.inspect(key.certificate).primaryUserId?.id }.getOrNull() }
}
