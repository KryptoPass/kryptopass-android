package org.kryptopass.screens.api

/** Something to remember, something to say or type, and something for where the attempts are counted. */
enum class SecretKind { Password, Phrase, Pin }

/** How hard it is to guess for somebody who can try without limit. */
enum class Strength { Weak, Fair, Strong, VeryStrong }

/** @param name in its own language. */
data class SecretLanguage(val id: String, val name: String)

/**
 * What the person wants.
 *
 * @param size characters, or words in a phrase. Null for the usual ones.
 * @param language of the letters or of the words. Null for the last one that was used, or the one of the phone.
 * @param excluded characters that must not appear.
 * @param followSite false when the rules known of the site are wrong or old.
 */
data class SecretRecipe(
    val kind: SecretKind = SecretKind.Password, val size: Int? = null,
    val capitals: Boolean = true, val digits: Boolean = true, val symbols: Boolean = true,
    val language: String? = null, val excluded: String = "", val followSite: Boolean = true,
)

/**
 * @param size the one it has: a site may not admit the one that was asked for.
 * @param sizes what can be chosen for this kind and this site.
 * @param language id of the one that was used. Null if it has none, as a PIN.
 * @param strength null where it means nothing, as in a PIN.
 * @param site whose rules are known, followed or not. Null if there are none.
 * @param notice what the person should know before using it, in words: that the site only admits something weaker, or may not
 * admit these letters.
 */
class Made(
    val secret: String, val size: Int, val sizes: IntRange, val language: String? = null, val strength: Strength? = null,
    val site: String? = null, val notice: String? = null,
) {
    override fun toString() = "Made(<redacted>)"
}
