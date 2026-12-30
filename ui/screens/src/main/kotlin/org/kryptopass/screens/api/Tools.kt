package org.kryptopass.screens.api

/** The squares of a QR code, row by row. */
class QrCode(val side: Int, private val dark: BooleanArray) {
    init { require(dark.size == side * side) }
    fun dark(x: Int, y: Int) = dark[y * side + x]
}

interface Tools {
    /** The kinds that [make] knows. */
    val kinds: List<SecretKind> get() = listOf(SecretKind.Password, SecretKind.Phrase)

    /** Whether [make] follows [SecretRecipe.excluded]. */
    val excludes: Boolean get() = false

    /** Those that can be chosen for a kind. With less than two, nothing is asked. */
    fun languages(kind: SecretKind): List<SecretLanguage> = emptyList()

    /**
     * Makes a new one. It is asked for again with each step of a slider, and the one before is cancelled: only the last one counts.
     *
     * @param address the site it is for, as it is written in the item.
     * @return [Outcome.Failed] when nothing can follow all of it, with what to change.
     */
    suspend fun make(recipe: SecretRecipe, address: String? = null): Outcome<Made>

    /** The person took what this gave. From here on its language is the usual one of its kind. */
    fun used(recipe: SecretRecipe) {}

    /** As a secret, and cleared after [Choices.clear]. Android itself says that it was copied. */
    fun copy(text: String)

    /** Null if it is too long for one. */
    fun qr(text: String): QrCode?

    /** Opens the camera and gives what an authenticator code says. */
    suspend fun scanCode(): Outcome<String>
    fun openSite(address: String)
    fun openSource()

    /** Where the person gets the last version of the app. */
    fun openUpdates() = openSource()
}
