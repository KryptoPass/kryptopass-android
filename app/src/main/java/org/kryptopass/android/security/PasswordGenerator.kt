package org.kryptopass.android.security

import java.security.SecureRandom
import kotlin.math.log2

data class PasswordOptions(
    val length: Int = PasswordGenerator.DEFAULT_LENGTH,
    val lowercase: Boolean = true,
    val uppercase: Boolean = true,
    val digits: Boolean = true,
    val symbols: Boolean = true,
    val excludeConfusing: Boolean = true,
)

enum class PassphraseSeparator(val value: String) {
    HYPHEN("-"),
    SPACE(" "),
    DOT("."),
    NONE(""),
}

data class PassphraseOptions(
    val wordCount: Int = PasswordGenerator.DEFAULT_WORD_COUNT,
    val separator: PassphraseSeparator = PassphraseSeparator.HYPHEN,
    val capitalize: Boolean = false,
)

object PasswordGenerator {
    const val MIN_LENGTH = 8
    const val MAX_LENGTH = 64
    const val DEFAULT_LENGTH = 20
    const val MIN_WORD_COUNT = 4
    const val MAX_WORD_COUNT = 8
    const val DEFAULT_WORD_COUNT = 6

    private const val LOWERCASE = "abcdefghijklmnopqrstuvwxyz"
    private const val UPPERCASE = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val DIGITS = "0123456789"
    private const val SYMBOLS = "!@#\$%^&*()-_=+[]{};:,.?/|~<>"
    private const val CONFUSING = "lI1O0"

    private val random = SecureRandom()

    fun generate(options: PasswordOptions): String {
        require(options.length in MIN_LENGTH..MAX_LENGTH) {
            "Password length must be between $MIN_LENGTH and $MAX_LENGTH"
        }

        val sets = selectedSets(options)
        require(sets.isNotEmpty()) { "At least one character set is required" }
        require(options.length >= sets.size) { "Password length is shorter than the selected character sets" }

        val pool = sets.joinToString("")
        val characters = CharArray(options.length)
        var index = 0
        sets.forEach { set ->
            characters[index++] = set[random.nextInt(set.length)]
        }
        while (index < characters.size) {
            characters[index++] = pool[random.nextInt(pool.length)]
        }

        for (position in characters.lastIndex downTo 1) {
            val swapWith = random.nextInt(position + 1)
            val current = characters[position]
            characters[position] = characters[swapWith]
            characters[swapWith] = current
        }

        return String(characters)
    }

    fun generatePassphrase(options: PassphraseOptions, words: List<String>): String {
        require(options.wordCount in MIN_WORD_COUNT..MAX_WORD_COUNT) {
            "Word count must be between $MIN_WORD_COUNT and $MAX_WORD_COUNT"
        }
        require(words.size >= options.wordCount) { "Word list is shorter than the requested passphrase" }

        val pool = words.toMutableList()
        val selected = List(options.wordCount) {
            pool.removeAt(random.nextInt(pool.size))
        }
        return selected.joinToString(options.separator.value) { word ->
            if (options.capitalize) word.replaceFirstChar { it.titlecase() } else word
        }
    }

    fun entropyBits(options: PasswordOptions): Int {
        val poolSize = selectedSets(options).sumOf { it.length }
        if (poolSize <= 1 || options.length <= 0) return 0
        return (options.length * log2(poolSize.toDouble())).toInt().coerceAtLeast(0)
    }

    fun passphraseEntropyBits(options: PassphraseOptions, wordListSize: Int): Int {
        if (wordListSize <= 1 || options.wordCount <= 0) return 0
        return (options.wordCount * log2(wordListSize.toDouble())).toInt().coerceAtLeast(0)
    }

    private fun selectedSets(options: PasswordOptions): List<String> = buildList {
        if (options.lowercase) add(withoutConfusing(LOWERCASE, options.excludeConfusing))
        if (options.uppercase) add(withoutConfusing(UPPERCASE, options.excludeConfusing))
        if (options.digits) add(withoutConfusing(DIGITS, options.excludeConfusing))
        if (options.symbols) add(SYMBOLS)
    }.filter { it.isNotEmpty() }

    private fun withoutConfusing(set: String, exclude: Boolean): String =
        if (exclude) set.filterNot { it in CONFUSING } else set
}
