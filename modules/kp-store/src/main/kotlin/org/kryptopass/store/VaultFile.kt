package org.kryptopass.store

/** What there is in the place of the vault. */
sealed interface VaultFile {
    /** No vault, and nothing that could hold data. */
    data object Absent : VaultFile

    /**
     * @param objects versions and deletion marks.
     * @param keys the fingerprints that they are encrypted to, in capitals: any of them may open part of it.
     */
    data class Present(val objects: Int, val keys: Set<String>) : VaultFile {
        override fun toString() = "Present(objects=$objects, keys=${keys.size})"
    }

    data object Damaged : VaultFile

    /** It is a vault, of a layout that this app does not know. */
    data object OtherVersion : VaultFile

    data object Unreadable : VaultFile
}

/** How making the place ready for another vault ended. */
enum class NewVaultResult {
    Done,

    /** Nothing was touched: whom the permission was taken back is not known, and they would come in again. */
    WouldForget,

    /** It could not, or could not make sure of it: look again. */
    Failed,
}

/** The place of the vault of the app: to look at it, to create it and to set it aside. */
interface VaultPlace {
    /**
     * It does not create or change the vault, except what SQLite undoes of a change that was cut in the middle. The first
     * time that it finds one it leaves outside it a copy of whom it took the permission back.
     */
    suspend fun look(): VaultFile

    /**
     * Creates a vault with no objects, whole or not at all. Only over [VaultFile.Absent]: with anything else it touches
     * nothing. After [NewVaultResult.Failed] it may be there, put in place and not made sure of.
     *
     * @param afterAnother this phone already had a vault: no copy of whom it took the permission back means lost, not none.
     */
    suspend fun create(afterAnother: Boolean): NewVaultResult

    /**
     * Keeps whatever there is under another name, whole and untouched. Only over [VaultFile.Present], [VaultFile.Damaged]
     * and [VaultFile.OtherVersion], and with nobody using it. If whom it took the permission back would be forgotten, it
     * touches nothing.
     */
    suspend fun setAside(): NewVaultResult
}
