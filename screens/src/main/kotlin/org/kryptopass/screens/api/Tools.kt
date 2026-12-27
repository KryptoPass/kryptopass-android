package org.kryptopass.screens.api

/** How a password is made. */
data class Recipe(val byWords: Boolean = false, val length: Int = 18, val words: Int = 5, val capitals: Boolean = true, val digits: Boolean = true, val symbols: Boolean = true)

/** The squares of a QR code, row by row. */
class QrCode(val side: Int, private val dark: BooleanArray) {
    init { require(dark.size == side * side) }
    fun dark(x: Int, y: Int) = dark[y * side + x]
}

interface Tools {
    /** Quick enough to be called while a slider moves. */
    fun generate(recipe: Recipe): String

    /** As a secret, and cleared after [Choices.clear]. Android itself says that it was copied. */
    fun copy(text: String)
    fun qr(text: String): QrCode

    /** Opens the camera and gives what an authenticator code says. */
    suspend fun scanCode(): Outcome<String>
    fun openSite(address: String)
    fun openSource()
}
