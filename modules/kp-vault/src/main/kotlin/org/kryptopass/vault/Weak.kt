package org.kryptopass.vault

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.core.ItemDocument

/**
 * Tells repeated passwords without keeping them: only a mark of each one, made with a key that is never written and goes
 * away when the vault closes.
 */
internal class PasswordMarks {
    private val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "HmacSHA256")

    fun of(document: ItemDocument): List<Mark> = document.eachValue().filter { (field, _) -> field.kind == ValueKind.Password }.map { (field, text) ->
        Mark(field.name, text.codePointCount(0, text.length) < SHORT, Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(text.toByteArray()).toByteString())
    }

    class Mark(val field: String, val short: Boolean, val value: ByteString)

    companion object {
        /** With fewer characters it can be found by trying them all. */
        const val SHORT = 12
    }
}
