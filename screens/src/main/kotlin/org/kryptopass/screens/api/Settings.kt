package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

enum class Looks { System, Light, Dark }
enum class Source { KeePass, Bitwarden, OnePassword, Google, Other }

/**
 * @param clear seconds until what was copied is cleared. Null never does it.
 * @param accent the colour that Android takes from the wallpaper instead of KDE's.
 * @param background it syncs with the app closed.
 * @param network the interface for the local network. Null uses all.
 * @param saved when the last backup of the vault was made.
 * @param pulledToEnd times that each gesture of the list was used, to stop hinting at it.
 */
data class Choices(
    val finger: Boolean = false, val clear: Int? = 30, val captures: Boolean = false, val autofill: Boolean = false,
    val looks: Looks = Looks.System, val accent: Boolean = false, val logos: Boolean = false,
    val background: Boolean = true, val onlyVpn: Boolean = false, val lanWithVpn: Boolean = true,
    val server: String = "", val network: String? = null, val saved: Long? = null,
    val pulledToEnd: Int = 0, val pulledToStart: Int = 0,
)

interface Settings {
    val choices: StateFlow<Choices>

    /** The interfaces that [Choices.network] can be. */
    val networks: List<String>
    val version: String

    /** For everything that only has to be remembered. What has its own function here does not change this way. */
    fun change(edit: (Choices) -> Choices)
    suspend fun finger(on: Boolean): Outcome<Unit>

    /** Android asks the person which app fills in. */
    suspend fun autofill(on: Boolean): Outcome<Unit>
    suspend fun backUp(): Outcome<Unit>
    suspend fun restore(): Outcome<Unit>
    suspend fun import(from: Source): Outcome<Unit>
}
