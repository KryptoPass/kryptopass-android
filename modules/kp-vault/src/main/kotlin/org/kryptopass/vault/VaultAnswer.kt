package org.kryptopass.vault

import org.kryptopass.keystore.KeyAnswer

/** How something asked of the vault ended. Nothing throws. */
sealed interface VaultAnswer<out T> {
    class Done<T>(val value: T) : VaultAnswer<T> { override fun toString() = "Done(<redacted>)" }
    /** The person closed the question, or the vault was locked meanwhile. */
    data object Cancelled : VaultAnswer<Nothing>
    /** The key was not to be had: the answer is never [KeyAnswer.Done]. */
    class NoKey(val answer: KeyAnswer<Nothing>) : VaultAnswer<Nothing> { override fun toString() = "NoKey(${answer.javaClass.simpleName})" }
    data class Refused(val reason: Refusal) : VaultAnswer<Nothing>
}

enum class Refusal {
    /** The vault is closed. */
    CLOSED,
    /** The item is not there any more. */
    GONE,
    /** Something new arrived and what was answered is no longer the question. */
    CHANGED,
    /** Its ways parted: first they have to be joined. */
    PARTED,
    /** This phone cannot read it. */
    UNREADABLE,
    /** It is also for a key whose public part is not here, and it would be left without it. */
    MISSING_KEY,
    UNKNOWN_FOLDER,
    /** The name of a folder is empty, too long or has more than one line. */
    FOLDER_NAME,
    /** A folder would end up inside itself. */
    FOLDER_CIRCLE,
    /** The ways differ in what cannot be joined: the kind of item or who it is for. */
    CANNOT_JOIN,
    /** What would be written breaks a rule that is about no field in particular. */
    INVALID,
    TOO_LARGE,
    NOT_A_BACKUP,
    /** The backup is for a key that is not in this phone. */
    FOREIGN_BACKUP,
    DAMAGED_BACKUP,
    /** The backup has pictures or links that only Desktop keeps. */
    UNSUPPORTED_BACKUP,
    /** The vault cannot be read from the disk, or written. */
    STORAGE,
    FAILED,
}
