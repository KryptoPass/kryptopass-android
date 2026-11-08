package org.kryptopass.android.vault

import java.security.SecureRandom

/** The character classes used by Desktop's kp-generator. */
internal object SecretGenerator {
    val alphabets = linkedMapOf(
        "lower" to "abcdefghijklmnopqrstuvwxyz",
        "upper" to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
        "digits" to "0123456789",
        "symbols" to "!@#\$%^&*()-_=+[]{};:,.?",
    )

    /** At least one character from each selected class, then an unbiased shuffle. */
    fun generate(length: Int, selected: Set<String>, excluded: String): String? {
        if (excluded.toByteArray(Charsets.UTF_8).size > 256) return null
        val classes = alphabets.filterKeys { it in selected }.values.map { alphabet ->
            alphabet.filterNot { it in excluded }
        }
        if (classes.isEmpty() || classes.any(String::isEmpty) || length < classes.size) return null
        val random = SecureRandom()
        val all = classes.joinToString("")
        val chars = CharArray(length)
        classes.forEachIndexed { index, alphabet -> chars[index] = alphabet[random.nextInt(alphabet.length)] }
        for (index in classes.size until length) chars[index] = all[random.nextInt(all.length)]
        for (index in chars.lastIndex downTo 1) {
            val other = random.nextInt(index + 1)
            val value = chars[index]
            chars[index] = chars[other]
            chars[other] = value
        }
        return String(chars)
    }
}
