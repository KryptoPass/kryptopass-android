package org.kryptopass.android.security

import android.content.Context
import java.text.Normalizer

enum class PassphraseLanguage(val assetPath: String) {
    SPANISH("wordlists/bip39-spanish.txt"),
    ENGLISH("wordlists/bip39-english.txt"),
}

object PassphraseWordList {
    fun load(context: Context, language: PassphraseLanguage): List<String> {
        val words = context.assets.open(language.assetPath).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { Normalizer.normalize(it.trim(), Normalizer.Form.NFC) }
                .filter { it.isNotEmpty() }
                .toList()
        }
        require(words.size >= 1024) { "Passphrase word list is incomplete" }
        return words
    }
}
