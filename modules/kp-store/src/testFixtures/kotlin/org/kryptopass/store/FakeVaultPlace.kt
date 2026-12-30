package org.kryptopass.store

/** The place of the vault without a disk. @param found what [look] says; [put] what a test wants there. */
class FakeVaultPlace(private var found: VaultFile = VaultFile.Absent) : VaultPlace {
    /** Creating fails while true. */
    var failing = false

    fun put(file: VaultFile) = synchronized(this) { found = file }

    override suspend fun look(): VaultFile = synchronized(this) { found }

    override suspend fun create(): Boolean = synchronized(this) {
        if (found != VaultFile.Absent || failing) return@synchronized false
        found = VaultFile.Present(0, emptySet())
        true
    }
}
