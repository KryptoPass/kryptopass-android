package org.kryptopass.android.services

import android.content.Context
import io.nayuki.qrcodegen.DataTooLongException
import io.nayuki.qrcodegen.QrCode as Drawn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.kryptopass.android.R
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.SecretClipboard
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.*

internal class AppTools(private val context: Context, private val generator: AppGenerator, private val clearAfter: () -> Int?, private val scope: CoroutineScope) : Tools {
    override val kinds = SecretKind.entries
    override val excludes = true
    override fun languages(kind: SecretKind) = generator.languages(kind)
    override suspend fun make(recipe: SecretRecipe, address: String?) = generator.make(recipe, address)
    override fun used(recipe: SecretRecipe) = generator.used(recipe)

    override fun copy(text: String) = SecretClipboard.copy(context, text, clearAfter())

    override fun qr(text: String): QrCode? {
        val drawn = try { Drawn.encodeText(text, Drawn.Ecc.MEDIUM) } catch (_: DataTooLongException) { return null }
        return QrCode(drawn.size, BooleanArray(drawn.size * drawn.size) { drawn.getModule(it % drawn.size, it / drawn.size) })
    }

    override suspend fun scanCode(): Outcome<String> {
        val text = Questions.scan(textOf(R.string.app_scan)) { read ->
            if (read.trim().startsWith("otpauth://", ignoreCase = true)) null else textOf(R.string.app_scan_wrong)
        }
        return if (text == null) Outcome.Cancelled else Outcome.Done(text.trim())
    }

    override fun openSite(address: String) { scope.launch { Windows.openSite(address) } }
    override fun openSource() = openSite("https://github.com/KryptoPass/kryptopass-android")
}
