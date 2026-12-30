package org.kryptopass.android.services

/** Who reads the vault for the screens. */
internal interface VaultReader {
    /** Forgets the one that it had open. False if it is still using it. */
    suspend fun letGo(): Boolean

    /** The vault can be had again: what was asked for meanwhile came to nothing. */
    fun back()
}

/** Who holds the vault open. Null, and [work] not begun, if it could not be let go. */
internal interface VaultBorrower {
    suspend fun <T : Any> withoutVault(work: suspend () -> T): T?
}

/**
 * Runs what changes the vault for another, with nobody using it. Every vault is made inside: old marks of Sync must not
 * find a new one.
 */
internal class VaultChange(private val reader: VaultReader, private val borrower: VaultBorrower) {
    /** Null: somebody would not let go, and [work] has not begun. */
    suspend operator fun <T : Any> invoke(work: suspend () -> T): T? {
        return try {
            if (reader.letGo()) borrower.withoutVault(work) else null
        } finally {
            // [work] may have said that the vault is ready while it could not be opened yet.
            reader.back()
        }
    }
}
